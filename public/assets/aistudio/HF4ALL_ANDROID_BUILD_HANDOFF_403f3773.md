# Hugging Face for All Android Build Handoff

## Build target

Build a native Android application that turns the current `hf4all` project into a local mobile controller for launching Hugging Face Spaces on remote GPU machines over SSH.

The phone is the control surface. The GPU workload remains on the remote Linux host. The app must:

1. accept a complete pasted SSH command or Vast `ssh://` URL;
2. connect to the remote host directly from Android;
3. collect the Hugging Face Space and launch settings through a normal form;
4. upload the existing remote bootstrap script;
5. run it interactively and display its live output;
6. surface remote questions as native Android prompts;
7. start native or Docker-backed Space execution on the GPU host;
8. maintain SSH local port forwards for the Space UI and optional file browser;
9. open those forwarded pages inside the app;
10. expose status, logs, stop, restart, and Bucket sync actions for later sessions.

This is not a terminal app and not a chat interface. It is an Android vending machine for remote Hugging Face Space deployment. The user fills a form, taps Launch, answers only the prompts that are actually needed, watches progress, and receives working local Space and Files tabs.

## Source of truth

Use these project files as the behavior source:

```text
hf4all/cli.py
hf4all/data/remote_bootstrap.sh
hf4all.sh
tests/test_cli.py
README.md
pyproject.toml
```

`hf4all.repo/hf4all/cli.py` and `hf4all.repo/hf4all/data/remote_bootstrap.sh` currently match the package copies. They are mirrors, not separate implementations.

The Android app should not translate the entire remote bootstrap into Kotlin. Package `hf4all/data/remote_bootstrap.sh` as an Android raw resource, upload it to `/tmp/hf4all-bootstrap.sh`, and execute it on the remote Linux machine. Kotlin replaces the local Python orchestration in `hf4all/cli.py`; Bash and its embedded Python continue to perform remote Linux provisioning.

Also package the management script behavior from `hf4all.sh`. Management actions may either upload a small dedicated management script or execute equivalent bounded commands through SSH. Do not run Linux provisioning locally on Android.

## Native Android shape

Use Kotlin, Jetpack Compose, Material 3, ViewModel, coroutines, Room or a small encrypted local database, Android Keystore, and an Android-compatible SSH library that supports:

- public-key authentication;
- password authentication when the user chooses it;
- interactive shell or exec channels with a PTY;
- SFTP or SCP upload;
- multiple concurrent channels on one connection;
- local port forwarding;
- host-key inspection;
- keepalives and reconnect handling.

If the user already has a working Android SSH/port-forwarding module from the earlier SSH app, reuse that module rather than building a second SSH stack.

## Main screens

### Connections

Show saved connection profiles and a prominent **New Connection** action. Each profile stores:

- display name;
- original pasted SSH text;
- SSH user;
- host;
- port;
- authentication method;
- private-key reference or encrypted password reference;
- last selected backend;
- last used Space and ports.

Actions:

- Connect
- Edit
- Duplicate
- Delete
- Test connection

### Launch Space

Use a conventional form:

- SSH connection profile
- Hugging Face Space URL or `owner/name`
- Backend: Auto, Native, or Docker
- Gradio port, default `7860`
- Docker image, shown only for Docker
- Use Xet downloads, default off
- Pre-download models, default off
- Start file browser, default on
- Shared remote/container folder, default `/data`
- File Browser port, default `3923`
- Force Hugging Face reauthentication, default off
- Open pages automatically, default on
- Start local tunnel, default on
- **Launch** button

Leaving the Space field blank switches the form to **File Manager Only** mode. It then hides Space, model, GPU, Docker, Civitai, and Gradio controls and requires a remote folder and File Browser port.

### Active Session

Show:

- current phase;
- connection status;
- backend;
- Space ID;
- remote host;
- GPU summary when emitted;
- remote Gradio endpoint;
- local forwarded Space URL;
- shared folder and local Files URL;
- live scrollable log;
- pending remote question, rendered as a native modal or inline form;
- Stop, Restart, Reconnect Tunnel, Logs, Status, and Disconnect controls.

When the tunnel is active, show two in-app browser tabs:

- **Space** at `http://127.0.0.1:GRADIO_PORT`
- **Files** at `http://127.0.0.1:FILES_PORT`

Use Android Custom Tabs or WebView. If WebView is used, treat both pages as loopback-only trusted session content and keep ordinary external navigation outside the embedded tab.

### Saved Deployments

Persist enough non-secret state to reopen or manage a previous deployment:

- connection profile ID;
- Space ID;
- backend;
- image reference;
- Gradio port;
- file-browser port;
- shared path;
- remote container/process names;
- remote source, cache, data, state, log, and PID locations;
- whether the last launch reached ready state.

Never persist Hugging Face or Civitai tokens in ordinary preferences or deployment records.

## Core models

Use models equivalent to:

```kotlin
enum class Backend { AUTO, NATIVE, DOCKER }
enum class AuthType { PRIVATE_KEY, PASSWORD }
enum class SessionPhase {
    IDLE,
    CONNECTING,
    UPLOADING_BOOTSTRAP,
    REMOTE_SETUP,
    WAITING_FOR_INPUT,
    STARTING_SERVICE,
    WAITING_FOR_READY,
    STARTING_TUNNELS,
    READY,
    FAILED,
    DISCONNECTED
}

data class SshConnection(
    val user: String,
    val host: String,
    val port: Int,
    val privateKeyId: String? = null,
    val passwordSecretId: String? = null
)

data class LaunchRequest(
    val connectionId: Long,
    val spaceId: String?,
    val backend: Backend,
    val imageRef: String?,
    val gradioPort: Int?,
    val reauthenticate: Boolean,
    val sharedPath: String?,
    val filesPort: Int?,
    val preloadModels: Boolean,
    val modelRepos: List<String>,
    val useXet: Boolean,
    val startTunnel: Boolean,
    val openPages: Boolean
)

data class ActiveSession(
    val request: LaunchRequest,
    val resolvedBackend: Backend,
    val phase: SessionPhase,
    val logLines: List<LogLine>,
    val remoteProcessActive: Boolean,
    val gradioForwardActive: Boolean,
    val filesForwardActive: Boolean,
    val pendingPrompt: RemotePrompt?
)
```

Keep secrets in Android Keystore-backed encrypted storage and pass them to remote commands only when needed.

## Complete local Android logic flow

### App and profile startup

1. Launch the Compose application.
2. Load saved SSH profiles and deployment records.
3. Load only secret references into normal UI state, never decrypted secret values.
4. Show Connections or the last active deployment.
5. If Android killed a previous foreground session, mark it disconnected until SSH state is checked again.
6. Use a foreground service while an SSH session or local tunnel is active so Android does not silently suspend the controller.
7. Show a persistent notification containing connection state and a Disconnect action.

### SSH input parsing

8. Accept either a complete normal SSH command or a Vast URL such as `ssh://root@sshX.vast.ai:PORT`.
9. Trim surrounding whitespace.
10. If input begins with `ssh://`, parse it as a URI.
11. Require a hostname.
12. Allow only an empty path or `/`.
13. Reject query parameters and fragments.
14. Reject passwords embedded in SSH URLs.
15. Default missing username to `root`.
16. Default missing port to `22`.
17. Preserve literal IPv6 hosts correctly.
18. Otherwise parse the input as shell-like tokens, respecting quoted paths.
19. Require the executable name to resolve to `ssh`.
20. Read `-p` or `--port` and its following value.
21. Read `-i` or `--identity-file` and its following value.
22. Consume `-o` and its following option without treating either as the endpoint.
23. Ignore other flags the parser does not use.
24. Treat the remaining non-flag token as the endpoint.
25. Split `user@host` at the final `@`.
26. Default an endpoint without a user to `root`.
27. Reject input with no host.
28. Validate the final port as `1..65535`.
29. Populate the connection form from the parsed result.
30. On Android, let the user import the referenced key with the Storage Access Framework because a desktop key path is not directly readable on the phone.
31. Copy imported key bytes into app-private encrypted storage and retain the source filename only as a label.

### Connection

32. The user taps **Connect** or **Launch**.
33. Resolve and decrypt the selected authentication material only for the connection attempt.
34. Open the SSH transport with a bounded connection timeout.
35. Present the server host-key fingerprint on first connection.
36. Save the accepted fingerprint with the profile.
37. On later connections, require the observed fingerprint to match the saved fingerprint unless the user explicitly replaces it.
38. Authenticate with the selected key or password.
39. Start SSH keepalives.
40. Open an exec channel and run a small identity command such as `id -u; uname -s; printf READY`.
41. Require a Linux-like remote response before enabling launch.
42. Retain the connected transport for upload, bootstrap execution, management channels, and port forwards.

### Launch form normalization

43. Trim the Space field.
44. Remove `https://huggingface.co/spaces/` or `http://huggingface.co/spaces/` from the beginning.
45. Remove a query string and surrounding `/` characters.
46. If nonblank, require exactly `owner/name` using letters, digits, dot, underscore, and hyphen.
47. A blank Space field means File Manager Only mode.
48. For Auto backend, select Native when the SSH hostname ends with `.vast.ai`, case-insensitively; otherwise select Docker.
49. Validate Gradio and Files ports independently as integers from `1` through `65535`.
50. When both services are enabled, require different port numbers.
51. Validate the shared path as an absolute POSIX path.
52. Reject `/` itself.
53. Reject any `..` segment.
54. Reject newline, carriage return, NUL, and colon.
55. Normalize duplicate separators and retain the absolute path.
56. For Docker mode, suggest `registry.hf.space/SPACE-SLUG:latest` where the slug lowercases the Space ID, replaces non-alphanumeric runs with `-`, and trims leading or trailing `-`.
57. Allow the user to replace that image reference with the exact image shown by the Space.
58. In File Manager Only mode, reject a launch with file browsing disabled because nothing would be started.

### Bootstrap preparation and upload

59. Load `remote_bootstrap.sh` from the APK raw resources.
60. Normalize its own source line endings to LF.
61. Do not rewrite, template, or interpolate the script body.
62. Upload it through SFTP or SCP to `/tmp/hf4all-bootstrap.sh`.
63. Set remote mode executable with `chmod +x`.
64. Construct the ten positional arguments in this exact order:

```text
1  SPACE_ID, blank for File Manager Only
2  IMAGE_REF, blank for Native or File Manager Only
3  GRADIO_PORT, blank for File Manager Only
4  REAUTH, 1 or 0
5  SHARED_PATH, blank when file browser is disabled
6  FILES_PORT, blank when file browser is disabled
7  PRELOAD_MODELS, 1 or 0
8  MODEL_REPOS, comma-separated or blank
9  BACKEND, native or docker
10 USE_XET, 1 or 0
```

65. Quote every argument for POSIX shell safety, including blank arguments.
66. Open an interactive exec or shell channel with a PTY.
67. Run `bash /tmp/hf4all-bootstrap.sh` with the quoted arguments.
68. Stream stdout and stderr into one ordered session log.
69. Parse `[hf4all]` lines into phase and status updates while retaining every raw line.
70. Do not treat the SSH command returning as success unless it emitted `HF4ALL_READY` or `HF4ALL_FILES_READY`.

## Remote bootstrap behavior

The following behavior remains inside the embedded Bash resource. Preserve it when updating the script for Android packaging.

### Initial mode and names

71. Enable strict Bash behavior with `set -Eeuo pipefail`.
72. Read the ten positional arguments.
73. Set readiness timeout from `HF4ALL_READY_TIMEOUT`, default `1200` seconds.
74. Set the hard per-model repository-size cap to `80,000,000,000` bytes.
75. If Space ID is blank, enter File Manager Only mode and use slug `standalone`.
76. Otherwise require either Native backend or a nonblank Docker image.
77. Default a missing Space port to `7860`.
78. Create a lowercase safe slug from the Space ID.
79. Derive main container name `hf4all-SLUG`.
80. Derive file container name `hf4all-files-SLUG`.
81. Require backend to be `native` or `docker`.
82. Require Xet choice to be `0` or `1`.

### Base remote packages

83. Set `DEBIAN_FRONTEND=noninteractive`.
84. Run `apt-get update`.
85. For File Manager Only, install CA certificates, curl, Python, pip, and venv support.
86. For a Space launch, additionally install Git, jq, and GnuPG.

### File Manager Only branch

87. Require a nonblank shared path.
88. Revalidate path and Files port remotely.
89. Use `/opt/hf4all-files` for state and history.
90. Use `/opt/hf4all-files-venv` for the Copyparty environment.
91. Create the shared directory and history directory.
92. If Copyparty is absent, create the venv and install or upgrade pip and Copyparty.
93. Otherwise reuse the existing venv.
94. Read the previous PID file when present.
95. Confirm the PID belongs to Copyparty in the expected venv before stopping it.
96. Start Copyparty with `nohup` on `127.0.0.1:FILES_PORT`.
97. Give the selected folder admin file access through `-v SHARED_PATH::A`.
98. Store history under `/opt/hf4all-files/hist`.
99. Store PID and log under `/opt/hf4all-files`.
100. Poll process state and loopback HTTP for up to 30 seconds.
101. On early exit, return the last 80 log lines and fail.
102. On success, emit `HF4ALL_FILES_READY http://127.0.0.1:FILES_PORT`.
103. Exit before Hugging Face login, GPU inspection, model download, Civitai prompt, Docker install, or Space setup.

### Hugging Face environment

104. Select the remote Python interpreter.
105. Native mode uses the existing `python3`, especially on Vast CUDA images.
106. Docker mode prefers installed Python 3.11.
107. If the distro offers Python 3.11 and its venv package, install them.
108. Otherwise use the default `python3` and report it.
109. Create `/opt/hf4all-venv`.
110. Upgrade pip and install `huggingface_hub[hf_xet]` inside it.
111. Require the resulting `hf` binary.
112. Ask the user to log in to Hugging Face on the remote host when reauthentication was requested or no valid login exists.
113. Otherwise reuse the existing remote Hugging Face login.
114. Determine the authenticated Hugging Face username.
115. Fail if the username cannot be determined.

### Android handling of remote prompts

116. Watch the PTY stream for Hugging Face authentication input.
117. Show a native secret-entry dialog rather than making the user type into a raw terminal.
118. Send the entered token to the PTY followed by newline.
119. Never append secret input to the visible log.
120. Never save the token in the deployment record.
121. Recognize the optional Civitai token prompt and handle it the same way.
122. Recognize model-selection prompts and show a multiline repository selector/input.
123. Recognize early compatibility and CUDA-kernel continuation prompts and show native Continue or Cancel dialogs.
124. If a prompt is not recognized, reveal a temporary raw-input field attached to the live session rather than deadlocking the bootstrap.

### Native GPU precheck

125. In Native mode, run `nvidia-smi` before Space setup.
126. Fail Native mode if `nvidia-smi` is unavailable.

### Docker metadata compatibility inspection

127. In Docker mode, inspect host GPU information with `nvidia-smi` before model downloads, Docker installation, or image pull.
128. Capture GPU count, name, driver, advertised CUDA version, compute capability when available, and VRAM.
129. Inspect the image registry manifest and config without pulling image layers.
130. Parse Docker and OCI image references, including tags and digests.
131. Handle bearer-token registry authentication.
132. Use the Hugging Face token for private `registry.hf.space` access.
133. Strip authorization on cross-origin redirects.
134. Prefer the Linux AMD64 manifest from a multi-architecture index.
135. Sum layer sizes for an image-size estimate.
136. Read CUDA version from image environment, labels, CUDA paths, base-image history, and wheel index references.
137. Read Torch versions from build history.
138. Detect effective flash-attn and transformer-engine installations.
139. Query the Hugging Face Space metadata and requested hardware.
140. Download only small relevant Space files: README, Dockerfile, pre-requirements, requirements, pyproject, and app file.
141. Parse CUDA wheel index, Dockerfile CUDA base, documented minimum CUDA, Torch pin, flash-attn, and transformer-engine requirements.
142. Print a host summary and Space target summary.
143. Warn on missing GPU or inaccessible image metadata.
144. Warn when driver-supported CUDA is older than the Space stack.
145. Warn when Blackwell compute capability requires CUDA 12.8 or Torch 2.7 and the Space is older.
146. Warn on Ada-class GPUs with CUDA below 11.8.
147. Warn when a new CUDA or Torch stack dropped the host GPU architecture.
148. Warn when flash-attn requires `sm_80+` and the host is older.
149. Warn when transformer-engine or H100/H200/L40S targeting exceeds the host architecture.
150. Compare requested HF hardware tier with approximate VRAM floors.
151. Return the special warning exit code when potential mismatches exist.
152. Ask whether to continue before any large downloads.
153. If the metadata check itself fails for an unclassified reason, report it and continue, matching the current script.

### Persistent Hugging Face cache and model preloading

154. Create `/opt/hf4all-cache/huggingface` and its `hub` directory.
155. Make the cache writable by Space processes that do not run as root.
156. If model preloading is disabled, continue without model discovery.
157. If enabled and no explicit model list was supplied, download only text/config Space source into `/opt/hf4all-space-source/SLUG`.
158. Scan `.py`, `.json`, `.yaml`, `.yml`, `.toml`, `.md`, and `.txt` files smaller than 2 MB.
159. Ignore `.cache` paths.
160. Detect model IDs in `from_pretrained`, `snapshot_download`, model/repo assignment fields, list entries, dictionaries, and dropdown-like string values.
161. Limit validation to the first 100 sorted candidates.
162. Confirm each candidate through the Hugging Face model API.
163. Display detected repositories.
164. Let the user accept all detected models or provide a replacement list.
165. If none are detected, allow a manual list or blank to skip.
166. Normalize commas and whitespace.
167. Validate every model as `owner/name`.
168. Query full model file metadata before download.
169. If any file size is unknown, refuse that model so the 80 GB cap stays hard.
170. Sum published sizes and refuse models above 80 GB.
171. Download accepted models into the shared HF cache.
172. When Xet is enabled, try high-performance Xet first.
173. If Xet fails, retry the same download using the standard Hub method with Xet disabled, 300-second timeout, and one worker.
174. When Xet is disabled, use the standard method directly.

### Common secrets

175. Retrieve the authenticated HF token from the remote HF CLI.
176. Export it only for the active launch setup.
177. Ask for an optional Civitai token without echo.
178. Leave the variable unset when blank.

## Native backend logic

179. Native mode uses the host's current CUDA/Python environment and does not install Docker.
180. Set source directory to `/opt/hf4all-spaces/SLUG`.
181. Set venv to `SOURCE_DIR/.hf4all-venv`.
182. Set log file to `/opt/hf4all-logs/SLUG.log`.
183. Set PID file to `/opt/hf4all-logs/SLUG.pid`.
184. Download the complete Space source into the persistent source directory.
185. Install Python development headers, compiler/build tools, pkg-config, FFmpeg, GL, GLib, SQLite, and SQLite development headers.
186. If `packages.txt` exists, strip comments and whitespace.
187. Accept only safe Debian package-name characters.
188. Fail on unsafe package entries.
189. Install listed system packages.
190. Create or reuse the Space venv.
191. Upgrade pip, wheel, and setuptools.
192. Install `pre-requirements.txt` first when present.
193. Filter `gradio` and `spaces` out of ordinary requirements before installing the remainder.
194. If source imports Torch but the venv lacks it, install Torch, torchvision, and torchaudio.
195. Read `sdk_version` from README YAML frontmatter.
196. Install that exact Gradio version plus `spaces`, or current Gradio plus `spaces` when unpinned.
197. Run `pip check`.
198. Read `app_file` from README frontmatter, defaulting to `app.py`.
199. Reject absolute, traversal-containing, missing, or unsafe app paths.
200. If a prior native PID is alive, stop it.
201. Create the shared path when file browsing is enabled.
202. Enter the source directory.
203. Bind Gradio to remote loopback at the selected port.
204. Set the persistent HF cache and 300-second Hub timeout.
205. Apply the selected Xet environment.
206. Export HF and optional Civitai tokens only into the launched process environment.
207. Start the app with `nohup` and store its PID.
208. Unset secrets from the bootstrap shell after launch.
209. Start native Copyparty when requested.
210. Poll remote loopback HTTP every two seconds until the readiness timeout.
211. If the process exits, show its last 120 log lines and fail.
212. On success, emit `HF4ALL_READY http://127.0.0.1:PORT`.

## Docker backend logic

### Docker and NVIDIA runtime

213. Install `docker.io` only when no Docker command exists.
214. If neither `nvidia-docker2` nor the NVIDIA Container Toolkit is installed, prefer available `nvidia-docker2`.
215. Otherwise add NVIDIA's signed toolkit repository and install the toolkit.
216. Run `nvidia-ctk runtime configure --runtime=docker` when available.
217. Restart Docker through systemd or service when possible.
218. If Docker still does not respond, try systemd, service, and finally direct `dockerd` under `nohup`.
219. Poll Docker readiness for 30 seconds.
220. On failure, print service and daemon logs and stop.
221. Log into `registry.hf.space` by piping the HF token to Docker stdin.
222. Pull the selected image.

### Persistent shared folder

223. If a shared folder is enabled, hash its container path and use the first 12 SHA-256 characters as a path key.
224. Use `/opt/hf4all-data/SLUG/PATH_KEY` as the host persistence directory.
225. Create it if missing.
226. If it is empty, create a temporary seed container from the Space image.
227. Copy existing contents from the selected container path into the host persistence directory.
228. If the image path is empty or absent, retain an empty persistence directory.
229. Remove the seed container.
230. On later launches, reuse the existing host data.
231. Bind the host persistence directory back onto the requested container path.

### Container network shim

232. Install a generated `sitecustomize.py` under `/opt/hf4all-site`.
233. Chain any existing sitecustomize module when possible.
234. Read the container Gradio port, default `7860`.
235. Wrap `socket.socket.bind` only for the selected Gradio port.
236. Rewrite loopback bind hosts to all interfaces inside the container.
237. Leave unrelated ports untouched.
238. Wrap `gradio.Blocks.launch` whether Gradio was imported before or after sitecustomize.
239. Rewrite loopback `server_name` and `node_server_name` arguments to `0.0.0.0`.
240. Avoid wrapping the same launch method more than once.

### Container environment and CUDA execution check

241. Mount persistent HF cache at `/hf-cache`.
242. Set container `HF_HOME=/hf-cache`.
243. Set Hub download timeout to 300 seconds.
244. Set Gradio container bind to `0.0.0.0:7860`.
245. Pass HF token through the environment without printing it.
246. Pass optional Civitai token only when provided.
247. Apply the selected Xet environment.
248. Run a disposable GPU container before launching the app.
249. Require `python3` in the image.
250. Import Torch when present.
251. Print Torch version, Torch CUDA version, CUDA availability, device name, and compute capability.
252. Allocate and execute a simple CUDA tensor operation and require `kernel_test=ok`.
253. If Torch is entirely absent, mark it for installation in the final container rather than failing immediately.
254. For other CUDA failures, show the exact output and ask whether to continue.

### Main Space container

255. Remove the previous same-name hf4all Space container when present.
256. Launch a detached Linux AMD64 container with all GPUs.
257. Publish only `127.0.0.1:SELECTED_PORT:7860` on the remote host.
258. Mount the site shim read-only.
259. Mount persistent cache and optional shared data.
260. Set unbuffered Python output and all required environment variables.
261. Require Python 3.
262. If Torch is missing, install it inside the running container before app start.
263. Print final Torch and CUDA information.
264. Prepend the shim directory to `PYTHONPATH`.
265. Run `python3 app.py` as the container process.
266. Unset HF and Civitai tokens from the bootstrap shell.
267. Start Docker Copyparty when requested.
268. Use `ghcr.io/9001/copyparty-ac:latest`.
269. Bind Copyparty only to remote loopback at the selected Files port.
270. Mount persistent data at `/w` with admin file access.
271. Use `--restart unless-stopped` for the file-browser container.
272. Poll the file browser for up to 30 seconds and show logs on failure.
273. Follow the main container's startup logs while polling Gradio.
274. Poll loopback Gradio every two seconds for the configured readiness timeout.
275. If the container exits early, scan the last 240 log lines for GPU, CUDA, architecture, Float8, cuDNN, driver, and OOM mismatch signatures.
276. When a compatibility signature is found, print the diagnosis and suggest a different GPU, CUDA build, or project.
277. Otherwise print the last 120 container log lines.
278. On success, stop the temporary log follower and emit `HF4ALL_READY http://127.0.0.1:PORT`.

## Local tunnel and ready behavior

279. When the bootstrap emits `HF4ALL_READY`, mark the remote Space service ready.
280. When it emits `HF4ALL_FILES_READY`, mark the remote file service ready.
281. If the user disabled tunneling, show the remote loopback endpoints and leave the SSH connection available for management.
282. Otherwise create local port forwarding from Android loopback Gradio port to remote `127.0.0.1:GRADIO_PORT`.
283. Create a second forward for the Files port when enabled.
284. Detect local port collisions before binding.
285. When the requested local port is occupied, offer another local port while retaining the original remote port.
286. Store local and remote ports separately because Android may choose a replacement local port.
287. Keep forwards inside the foreground service.
288. Mark session Ready only after the requested forwards are listening locally.
289. Open the Space and Files tabs when automatic opening is enabled.
290. If the SSH transport drops, leave the remote service running, mark tunnels disconnected, and expose **Reconnect Tunnel**.
291. Reconnecting a tunnel must not rerun provisioning or recreate the Space.
292. Disconnecting locally closes SSH channels and forwards but does not automatically stop remote containers or processes.

## Management operations

Expose the root `hf4all.sh` behavior as buttons and remote SSH actions.

### Doctor

293. Display remote kernel and PID 1/init process.
294. Report whether `nvidia-smi`, Docker, `nvidia-ctk`, `nvcc`, Python, HF CLI, `hf-mount`, curl, and jq exist.
295. When available, show GPU name, driver, and total memory.
296. Report Docker daemon readiness.

### Status

297. For Docker, inspect the saved Space container and file-browser container.
298. Show container name, status, ports, and image.
299. For Native, read the saved PID and confirm it is alive.
300. Show the configured port and latest ready state.

### Logs

301. For Docker, follow the last 200 container log lines.
302. For Native, follow `/opt/hf4all-logs/SLUG.log`.
303. Stream logs through a cancellable SSH channel without closing the main connection.

### Stop

304. For Docker, stop the Space container without deleting persistent cache or data.
305. Offer a separate option to stop the file-browser container.
306. For Native, terminate the PID only when it matches the expected Space process.
307. Closing the Android tunnel is separate from stopping the remote service.

### Restart

308. For Docker, restart the existing Space container.
309. For Native, stop the current PID, re-read `app_file`, restore Gradio and HF cache environment, restart under `nohup`, and rewrite the PID.
310. Re-run readiness polling after restart.
311. Re-establish tunnels after the service becomes ready.

### Bucket support and sync-back

312. Preserve the root shell controller's optional Hugging Face Bucket behavior as an advanced launch section.
313. Allow an existing Bucket ID and host data path.
314. If `hf-mount` exists remotely, mount the Bucket live at the host data path.
315. Otherwise offer a staged `hf buckets sync` into that path.
316. Clearly label staged mode so later writes are not assumed uploaded.
317. For Sync Back, require a configured Bucket.
318. Ask for a fresh HF token through a secret dialog when remote auth is invalid.
319. Show the exact source and destination and ask for confirmation.
320. Run `hf buckets sync HOST_DATA hf://buckets/BUCKET_ID`.
321. Stream transfer output and completion status.

## State, security, and lifecycle

322. Store connection settings and deployment metadata locally, but store credentials only through Keystore-backed encryption.
323. Do not put HF or Civitai tokens in Room rows, logs, notifications, crash reports, command previews, or analytics.
324. Redact any echoed secret if a remote tool unexpectedly repeats it.
325. Keep remote services bound to `127.0.0.1`; access control is possession of the SSH session.
326. Never publish Copyparty or Gradio on the remote public interface.
327. Treat imported private keys as secrets and never export them without an explicit user action.
328. Keep accepted host-key fingerprints per profile.
329. Preserve `/opt/hf4all-cache`, `/opt/hf4all-data`, `/opt/hf4all-spaces`, `/opt/hf4all-files`, and `/opt/hf4all-logs` across app reconnects and relaunches.
330. Do not delete remote caches or persistent outputs during normal retry, stop, restart, or reconnect.
331. If the app is backgrounded, keep active SSH forwarding in a foreground service.
332. If the OS kills the UI activity, allow it to rebind to the running session service.
333. Save bounded log history locally and allow full logs to remain remote.
334. Allow the user to copy or export a sanitized session log.

## Error handling inside the app

335. Every failure stays on the current screen with its exact remote or local error.
336. Keep all completed form fields and selections after an error.
337. Offer the smallest relevant retry: reconnect SSH, re-upload bootstrap, answer prompt, restart tunnel, retry readiness, or rerun full launch.
338. Do not rerun a successful remote bootstrap merely because an Android browser tab failed to open.
339. Distinguish authentication failure, host-key mismatch, upload failure, remote command failure, user cancellation, readiness timeout, service exit, and tunnel bind failure.
340. When the bootstrap exits, retain its exit code and last log lines.
341. Recognize the script's explicit compatibility messages and show them in a GPU compatibility panel.
342. If Android loses connectivity, keep the deployment record and allow reconnect without discarding remote state.

## Direct Android construction sequence

Follow this as one continuous build-and-repair pass.

1. Create the Kotlin/Compose Android project.
2. Add the SSH, SFTP/SCP, local-forwarding, lifecycle, foreground-service, encrypted-storage, Room, and browser dependencies.
3. Import or reuse the already-working Android SSH/port-forwarding module.
4. Add connection, launch, deployment, active-session, prompt, and log models.
5. Build the SSH command and `ssh://` parser with the exact normalization rules above.
6. Build encrypted key/password import and host-key fingerprint storage.
7. Build the Connections screen and connection test.
8. Build the Launch Space form with conditional File Manager Only, Native, and Docker fields.
9. Add all validation and backend auto-selection.
10. Package the current `hf4all/data/remote_bootstrap.sh` as a raw resource.
11. Implement LF-normalized upload to `/tmp/hf4all-bootstrap.sh`.
12. Implement safe positional-argument quoting and interactive PTY execution.
13. Stream remote output into session state and the visible log.
14. Implement recognized prompt parsing for HF login, Civitai token, model selection, and compatibility confirmation.
15. Implement secret-safe PTY replies and generic fallback input.
16. Implement the foreground SSH session service and local port forwards.
17. Build Space and Files browser tabs.
18. Implement saved deployments and tunnel-only reconnection.
19. Add Doctor, Status, Logs, Stop, Restart, and Sync Back actions.
20. Add the optional Bucket controls and remote behavior.
21. Add notification controls and activity-to-service rebinding.
22. Add sanitized log export.
23. Build the APK.
24. Read any Android, Kotlin, Gradle, manifest, SSH-library, or runtime error exactly as emitted.
25. Repair it in place and build again.
26. Continue the build-and-repair loop until the app installs and launches.
27. Run the complete flow inside the app: connect, upload, provision, answer prompts, receive Ready, bind forwards, and load the local web tabs.
28. Fix any runtime failure in the same loop.
29. Leave a directly openable Android Studio project and an installable APK.

## Source-to-Android mapping

| Current project logic | Android implementation |
| --- | --- |
| `ask` | Compose text fields, dialogs, and defaults |
| `normalize_space` | Space field validator |
| `image_slug` | suggested HF registry image name |
| `normalize_container_path` | shared-folder validator |
| `normalize_port` | form port validator |
| `normalize_model_repos` | model-list parser and deduplicator |
| `SSHConnection` | saved Android connection model |
| `parse_ssh_connection` | pasted command and Vast URL parser |
| `ssh_base` | SSH-library session/channel configuration |
| desktop `scp` | SFTP/SCP upload channel |
| desktop SSH bootstrap command | interactive PTY exec channel |
| `subprocess.Popen` SSH tunnel | foreground-service local forwards |
| `webbrowser.open` | Space and Files app tabs |
| `remote_bootstrap.sh` | embedded raw resource executed remotely |
| `hub_download` | remote Xet-first download with standard fallback |
| `detect_space_models` | remote source scan and Hub validation |
| `check_model_download_size` | hard 80 GB pre-download limit |
| `check_space_gpu_compatibility` | remote compatibility phase surfaced in the UI |
| `install_container_network_shim` | unchanged remote sitecustomize generation |
| `start_file_browser` | Docker Copyparty remote action |
| `start_native_file_browser` | venv Copyparty remote action |
| `install_native_space_dependencies` | unchanged remote native provisioning |
| `launch_native_space` | Native launch phase and PID/log state |
| Docker main path | Docker launch phase and container state |
| `hf4all.sh doctor` | Doctor screen/action |
| `status_cmd` | deployment status action |
| `logs_cmd` | cancellable log channel |
| `stop_cmd` | Stop action |
| `restart_cmd` | Restart action |
| `sync_back_cmd` | confirmed Bucket sync action |
| `tests/test_cli.py` | Android unit tests for mode branching, command arguments, cache settings, and prompt behavior |

### Complete named-function inventory

The following entries close the loop on every remaining named routine in the current Python and Bash sources. Small shell helpers remain remote helpers; the Android app presents their output and controls their invocation.

| Source routine | Ownership in the Android build |
| --- | --- |
| `parse_ssh_command` | compatibility wrapper around the Android SSH parser |
| `say` | remote status line retained in the session log |
| `note` | remote informational line retained and phase-classified |
| `die` | remote fatal line converted to failed session state |
| `have` | unchanged remote command-availability helper |
| `need_root` | remote management-action privilege check |
| `read_token` | native secret dialog feeding the interactive remote channel |
| `apt_install` | unchanged remote apt wrapper |
| `ensure_base_tools` | unchanged remote dependency bootstrap |
| `ensure_hf_cli` | unchanged remote HF CLI installation |
| `normalize_space_id` | Android Space validator plus remote management-script validation |
| `safe_slug` | shared deterministic deployment slug helper |
| `hf_username` | unchanged remote whoami lookup with token kept off argv |
| `validate_hf_access` | remote Space-access check surfaced in the UI |
| `write_state` | remote mode-0600 deployment state plus Android deployment metadata |
| `load_state` | management action reads verified remote state |
| `docker_daemon_ready` | remote Docker readiness helper |
| `start_docker_daemon` | remote systemd, service, or direct-dockerd start path |
| `restart_docker_daemon` | remote runtime reconfiguration restart path |
| `ensure_docker` | Docker installation and readiness phase |
| `add_nvidia_container_repo` | remote signed NVIDIA repository setup |
| `ensure_nvidia_runtime` | remote NVIDIA Container Toolkit setup |
| `test_docker_gpu` | remote disposable GPU-container check |
| `prepare_bucket` | advanced live-mount or staged Bucket setup |
| `container_exists` | remote existing-container lookup |
| `wait_for_http` | remote loopback readiness polling surfaced as session progress |
| `launch_docker` | Docker deployment action and state creation |
| `install_packages_txt` | safe remote Debian package-list parser |
| `read_space_metadata` | remote README YAML-frontmatter reader |
| `install_native_dependencies` | legacy management-script native dependency installer |
| `launch_wizard` | replaced by the Compose Launch Space form and session coordinator |
| `preload_space_models` | remote model discovery, selection, size check, and download phase |
| `validate_file_share` | Android pre-validation plus authoritative remote validation |
| `cleanup_logs` | remote follower cleanup when readiness completes or the script exits |
| `compatibility_failure` | remote log-signature classifier rendered as GPU diagnosis |
| `usage` | replaced by Android navigation and contextual help |

## Required automated checks in the Android project

These are ordinary implementation tests, not a staged deployment process.

- Blank Space plus Files enabled produces only a Files forward and no Gradio forward.
- Blank Space plus Files disabled is rejected.
- Vast `ssh://` input defaults Auto backend to Native.
- Ordinary hosts default Auto backend to Docker.
- Full SSH command parsing preserves user, host, mapped port, and imported identity reference.
- Space URLs normalize to `owner/name`.
- Shared path rejects `/`, traversal, colon, and control characters.
- Ports reject non-numeric and out-of-range values.
- Gradio and Files ports cannot collide.
- Remote argument order stays exactly compatible with the ten-argument bootstrap.
- Enabling model preload leaves model selection to the remote scan when no explicit list exists.
- File Manager Only exits before HF, GPU, model, Civitai, and Docker phases.
- The app never displays typed secret text in session logs.
- Tunnel reconnect does not rerun bootstrap.
- Closing a tunnel does not stop the remote workload.
- The embedded bootstrap resource retains its model cap, cache mounts, Xet fallback, network shim, native branch, Docker branch, and ready markers.

## Finished behavior

The result should feel like this:

1. Open the app.
2. Paste the rental provider's complete SSH connection.
3. Choose or paste a Hugging Face Space.
4. Adjust the few visible launch choices.
5. Tap Launch.
6. Enter Hugging Face or Civitai credentials only if requested.
7. Watch the app perform remote setup and model preparation.
8. Land directly in the forwarded Space UI.
9. Switch to Files for drag-and-drop-style upload/download and output retrieval.
10. Return later to reconnect, inspect logs, restart, stop, or sync persistent data.

That is the Android version of Hugging Face for All.
