#!/usr/bin/env bash
set -Eeuo pipefail

# HF4All Remote Bootstrap Script (Linux GPU host)
# Ten positional arguments in exact canonical order:
# 1  SPACE_ID        (blank for File Manager Only)
# 2  IMAGE_REF       (blank for Native or File Manager Only)
# 3  GRADIO_PORT     (blank for File Manager Only; default 7860)
# 4  REAUTH          (1 or 0)
# 5  SHARED_PATH     (blank when file browser is disabled)
# 6  FILES_PORT      (blank when file browser is disabled)
# 7  PRELOAD_MODELS  (1 or 0)
# 8  MODEL_REPOS     (comma-separated or blank)
# 9  BACKEND         (native or docker)
# 10 USE_XET         (1 or 0)

SPACE_ID="${1:-}"
IMAGE_REF="${2:-}"
GRADIO_PORT="${3:-}"
REAUTH="${4:-0}"
SHARED_PATH="${5:-}"
FILES_PORT="${6:-}"
PRELOAD_MODELS="${7:-0}"
MODEL_REPOS="${8:-}"
BACKEND="${9:-docker}"
USE_XET="${10:-0}"

HF4ALL_READY_TIMEOUT="${HF4ALL_READY_TIMEOUT:-1200}"
MAX_MODEL_BYTES=80000000000

LOG_FOLLOWER_PID=""
cleanup_logs() {
  if [[ -n "${LOG_FOLLOWER_PID:-}" ]] && kill -0 "$LOG_FOLLOWER_PID" 2>/dev/null; then
    kill "$LOG_FOLLOWER_PID" 2>/dev/null || true
    wait "$LOG_FOLLOWER_PID" 2>/dev/null || true
  fi
}
trap cleanup_logs EXIT

say()  { printf '[hf4all] %s\n' "$*"; }
note() { printf '[hf4all][info] %s\n' "$*"; }
die()  { printf '[hf4all][error] %s\n' "$*" >&2; exit 1; }
have() { command -v "$1" >/dev/null 2>&1; }

need_root() {
  if [[ "$(id -u)" -ne 0 ]]; then
    die "Root privileges are required for remote provisioning."
  fi
}

safe_slug() {
  local raw="$1"
  if [[ -z "$raw" ]]; then
    printf 'standalone'
    return
  fi
  printf '%s' "$raw" \
    | tr '[:upper:]' '[:lower:]' \
    | sed -E 's/[^a-z0-9]+/-/g; s/^-+//; s/-+$//'
}

validate_file_share() {
  local path="$1"
  local port="$2"
  [[ -n "$path" ]] || die "Shared path must not be blank."
  [[ "$path" == /* ]] || die "Shared path must be an absolute POSIX path: $path"
  [[ "$path" != "/" ]] || die "Shared path cannot be /."
  [[ "$path" != *:* ]] || die "Shared path cannot contain colon."
  if [[ "$path" == *$'\n'* || "$path" == *$'\r'* ]]; then
    die "Shared path contains control characters."
  fi
  if [[ "/$path/" == *"/../"* ]]; then
    die "Shared path cannot contain '..' traversal segments."
  fi
  [[ "$port" =~ ^[0-9]+$ ]] && (( port >= 1 && port <= 65535 )) || die "Invalid files port: $port"
}

apt_install() {
  DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends "$@"
}

ensure_base_tools() {
  local files_only="$1"
  say "PHASE:REMOTE_SETUP Updating base remote packages"
  export DEBIAN_FRONTEND=noninteractive
  apt-get update -qq
  if [[ "$files_only" == "1" ]]; then
    apt_install ca-certificates curl python3 python3-pip python3-venv
  else
    apt_install ca-certificates curl python3 python3-pip python3-venv git jq gnupg
  fi
}

wait_for_http() {
  local url="$1"
  local timeout="$2"
  local check_pid="${3:-}"
  local check_container="${4:-}"
  local elapsed=0
  while (( elapsed < timeout )); do
    if curl -fsS --max-time 3 "$url" >/dev/null 2>&1; then
      return 0
    fi
    if [[ -n "$check_pid" ]] && ! kill -0 "$check_pid" 2>/dev/null; then
      return 2
    fi
    if [[ -n "$check_container" ]]; then
      local running
      running="$(docker inspect -f '{{.State.Running}}' "$check_container" 2>/dev/null || echo false)"
      if [[ "$running" != "true" ]]; then
        return 3
      fi
    fi
    sleep 2
    elapsed=$((elapsed + 2))
  done
  return 1
}

start_native_file_browser() {
  local shared_path="$1"
  local files_port="$2"
  validate_file_share "$shared_path" "$files_port"
  say "PHASE:STARTING_SERVICE Preparing native Copyparty file browser on 127.0.0.1:${files_port}"

  local state_dir="/opt/hf4all-files"
  local venv_dir="/opt/hf4all-files-venv"
  local hist_dir="${state_dir}/hist"
  local pid_file="${state_dir}/copyparty.pid"
  local log_file="${state_dir}/copyparty.log"

  mkdir -p "$shared_path" "$state_dir" "$hist_dir"

  if [[ ! -x "${venv_dir}/bin/copyparty" ]]; then
    python3 -m venv "$venv_dir"
    "${venv_dir}/bin/pip" install --upgrade pip >/dev/null
    "${venv_dir}/bin/pip" install --upgrade copyparty >/dev/null
  else
    note "Reusing existing Copyparty virtual environment at ${venv_dir}"
  fi

  if [[ -f "$pid_file" ]]; then
    local old_pid
    old_pid="$(cat "$pid_file" 2>/dev/null || true)"
    if [[ -n "$old_pid" && "$old_pid" =~ ^[0-9]+$ ]] && kill -0 "$old_pid" 2>/dev/null; then
      local cmdline
      cmdline="$(tr '\0' ' ' < "/proc/${old_pid}/cmdline" 2>/dev/null || true)"
      if [[ "$cmdline" == *"${venv_dir}"* && "$cmdline" == *"copyparty"* ]]; then
        note "Stopping prior Copyparty PID ${old_pid}"
        kill "$old_pid" 2>/dev/null || true
        sleep 1
        kill -9 "$old_pid" 2>/dev/null || true
      fi
    fi
  fi

  nohup "${venv_dir}/bin/copyparty" \
    -i 127.0.0.1 \
    -p "$files_port" \
    --hist "$hist_dir" \
    -v "${shared_path}::A" \
    >"$log_file" 2>&1 </dev/null &
  local new_pid=$!
  printf '%s\n' "$new_pid" >"$pid_file"

  local rc=0
  wait_for_http "http://127.0.0.1:${files_port}/" 30 "$new_pid" "" || rc=$?
  if (( rc != 0 )); then
    say "Copyparty failed to start (code ${rc}). Last 80 log lines:"
    tail -n 80 "$log_file" 2>/dev/null || true
    die "Native file browser failed to become ready."
  fi
  note "Native file browser ready on http://127.0.0.1:${files_port}"
}

select_hf_python() {
  if [[ "$BACKEND" == "native" ]]; then
    command -v python3
    return
  fi
  if have python3.11; then
    command -v python3.11
    return
  fi
  if apt-cache show python3.11 >/dev/null 2>&1 && apt-cache show python3.11-venv >/dev/null 2>&1; then
    apt_install python3.11 python3.11-venv >/dev/null 2>&1 || true
    if have python3.11; then
      command -v python3.11
      return
    fi
  fi
  local fallback
  fallback="$(command -v python3)"
  note "Python 3.11 unavailable; using default ${fallback}"
  printf '%s' "$fallback"
}

ensure_hf_cli() {
  say "PHASE:REMOTE_SETUP Setting up Hugging Face CLI environment"
  local pybin
  pybin="$(select_hf_python)"
  local venv="/opt/hf4all-venv"
  if [[ ! -x "${venv}/bin/python" ]]; then
    "$pybin" -m venv "$venv"
  fi
  "${venv}/bin/pip" install --upgrade pip >/dev/null
  "${venv}/bin/pip" install --upgrade "huggingface_hub[hf_xet]" >/dev/null
  [[ -x "${venv}/bin/hf" ]] || die "Required hf CLI binary was not installed in ${venv}/bin/hf"
}

hf_username() {
  /opt/hf4all-venv/bin/python - <<'PY'
import sys
from huggingface_hub import HfApi, get_token
tok = get_token()
if not tok:
    sys.exit(1)
info = HfApi(token=tok).whoami()
name = info.get("name") or info.get("user") or ""
if not name:
    sys.exit(1)
print(name)
PY
}

read_token() {
  local prompt_tag="$1"
  local prompt_msg="$2"
  printf '%s %s\n' "$prompt_tag" "$prompt_msg"
  local val=""
  IFS= read -r -s val || true
  printf '\n'
  printf '%s' "$val"
}

ensure_hf_login() {
  local user=""
  if [[ "$REAUTH" != "1" ]]; then
    user="$(hf_username 2>/dev/null || true)"
  fi
  if [[ -z "$user" ]]; then
    local token
    token="$(read_token 'HF4ALL_PROMPT:HF_TOKEN' 'Enter your Hugging Face access token:')"
    [[ -n "$token" ]] || die "Hugging Face authentication token is required."
    HF_LOGIN_TOKEN="$token" /opt/hf4all-venv/bin/python - <<'PY'
import os
from huggingface_hub import login
login(token=os.environ["HF_LOGIN_TOKEN"], add_to_git_credential=False)
PY
    unset token
    user="$(hf_username 2>/dev/null || true)"
  else
    note "Reusing existing Hugging Face login for ${user}"
  fi
  [[ -n "$user" ]] || die "Unable to verify authenticated Hugging Face username."
  note "Authenticated on Hugging Face as ${user}"
}

check_space_gpu_compatibility() {
  local space_id="$1"
  local image_ref="$2"
  say "PHASE:REMOTE_SETUP Inspecting host GPU and Space container metadata"
  local rc=0
  HF_TOKEN_ENV="${HF_TOKEN:-}" /opt/hf4all-venv/bin/python - "$space_id" "$image_ref" <<'PY' || rc=$?
import json, os, re, subprocess, sys, urllib.request, urllib.error, urllib.parse

space_id = sys.argv[1]
image_ref = sys.argv[2]
hf_token = os.environ.get("HF_TOKEN_ENV") or ""
warnings = []

# 1. Inspect host GPU
gpu_info = {"count": 0, "name": "none", "driver": "unknown", "cuda": "unknown", "cc": None, "vram_mb": 0}
try:
    out = subprocess.check_output(
        ["nvidia-smi", "--query-gpu=name,driver_version,memory.total,compute_cap", "--format=csv,noheader,nounits"],
        text=True, stderr=subprocess.STDOUT
    ).strip()
    lines = [l.strip() for l in out.splitlines() if l.strip()]
    gpu_info["count"] = len(lines)
    if lines:
        parts = [p.strip() for p in lines[0].split(",")]
        gpu_info["name"] = parts[0] if len(parts) > 0 else "unknown"
        gpu_info["driver"] = parts[1] if len(parts) > 1 else "unknown"
        gpu_info["vram_mb"] = int(float(parts[2])) if len(parts) > 2 and parts[2].replace('.','',1).isdigit() else 0
        if len(parts) > 3 and re.match(r"^\d+\.\d+$", parts[3]):
            gpu_info["cc"] = float(parts[3])
    smi_full = subprocess.check_output(["nvidia-smi"], text=True, stderr=subprocess.STDOUT)
    m = re.search(r"CUDA Version:\s*(\d+\.\d+)", smi_full)
    if m:
        gpu_info["cuda"] = m.group(1)
except Exception as exc:
    warnings.append(f"Host GPU missing or nvidia-smi failed: {exc}")

# 2. Parse OCI / Docker image reference
def parse_image_ref(ref):
    digest = None
    if "@" in ref:
        ref, digest = ref.split("@", 1)
    first_slash = ref.find("/")
    if first_slash != -1 and ("." in ref[:first_slash] or ":" in ref[:first_slash] or ref[:first_slash] == "localhost"):
        registry = ref[:first_slash]
        rest = ref[first_slash+1:]
    else:
        registry = "registry-1.docker.io"
        rest = ref if "/" in ref else f"library/{ref}"
    if digest:
        repo, tag = rest, digest
    elif ":" in rest.split("/")[-1]:
        repo, tag = rest.rsplit(":", 1)
    else:
        repo, tag = rest, "latest"
    return registry, repo, tag

class NoCrossOriginAuthRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        new_req = super().redirect_request(req, fp, code, msg, headers, newurl)
        if new_req is None:
            return None
        old_host = urllib.parse.urlparse(req.full_url).netloc
        new_host = urllib.parse.urlparse(newurl).netloc
        if old_host != new_host and "Authorization" in new_req.headers:
            del new_req.headers["Authorization"]
        return new_req

opener = urllib.request.build_opener(NoCrossOriginAuthRedirect)

def fetch_registry_json(url, headers, registry):
    req = urllib.request.Request(url, headers=headers)
    try:
        with opener.open(req, timeout=20) as resp:
            return json.loads(resp.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as e:
        if e.code == 401 and "www-authenticate" in e.headers:
            auth_hdr = e.headers["www-authenticate"]
            m_realm = re.search(r'realm="([^"]+)"', auth_hdr)
            m_service = re.search(r'service="([^"]+)"', auth_hdr)
            m_scope = re.search(r'scope="([^"]+)"', auth_hdr)
            if m_realm:
                params = {}
                if m_service: params["service"] = m_service.group(1)
                if m_scope: params["scope"] = m_scope.group(1)
                tok_url = m_realm.group(1) + ("?" + urllib.parse.urlencode(params) if params else "")
                tok_headers = {}
                if registry == "registry.hf.space" and hf_token:
                    import base64
                    b64 = base64.b64encode(f"hf:{hf_token}".encode()).decode()
                    tok_headers["Authorization"] = f"Basic {b64}"
                with opener.open(urllib.request.Request(tok_url, headers=tok_headers), timeout=20) as tr:
                    tok_data = json.loads(tr.read().decode("utf-8", "replace"))
                bearer = tok_data.get("token") or tok_data.get("access_token")
                if bearer:
                    headers2 = dict(headers)
                    headers2["Authorization"] = f"Bearer {bearer}"
                    with opener.open(urllib.request.Request(url, headers=headers2), timeout=20) as resp2:
                        return json.loads(resp2.read().decode("utf-8", "replace"))
        raise

image_size_bytes = 0
img_cuda = None
img_torch = None
uses_flash_attn = False
uses_te = False

try:
    registry, repo, tag = parse_image_ref(image_ref)
    accept = ", ".join([
        "application/vnd.oci.image.index.v1+json",
        "application/vnd.docker.distribution.manifest.list.v2+json",
        "application/vnd.oci.image.manifest.v1+json",
        "application/vnd.docker.distribution.manifest.v2+json",
    ])
    manifest = fetch_registry_json(f"https://{registry}/v2/{repo}/manifests/{tag}", {"Accept": accept}, registry)
    if "manifests" in manifest:
        chosen = None
        for m in manifest["manifests"]:
            plat = m.get("platform", {})
            if plat.get("os") == "linux" and plat.get("architecture") == "amd64":
                chosen = m["digest"]
                break
        if chosen:
            manifest = fetch_registry_json(f"https://{registry}/v2/{repo}/manifests/{chosen}", {"Accept": accept}, registry)
    for layer in manifest.get("layers", []):
        image_size_bytes += int(layer.get("size", 0))
    cfg_digest = manifest.get("config", {}).get("digest")
    if cfg_digest:
        cfg = fetch_registry_json(f"https://{registry}/v2/{repo}/blobs/{cfg_digest}", {}, registry)
        blob_text = json.dumps(cfg)
        m_cu = re.search(r"(?:CUDA_VERSION=|cuda-?(\d+\.\d+)|cu(\d{2,3}))", blob_text, re.I)
        if m_cu:
            raw_cu = m_cu.group(1) or m_cu.group(2)
            if raw_cu and "." not in raw_cu and len(raw_cu) >= 3:
                img_cuda = f"{raw_cu[:-1]}.{raw_cu[-1]}"
            elif raw_cu:
                img_cuda = raw_cu
        m_torch = re.search(r"torch==?(\d+\.\d+(?:\.\d+)?)", blob_text)
        if m_torch:
            img_torch = m_torch.group(1)
        if re.search(r"flash[-_]?attn", blob_text, re.I):
            uses_flash_attn = True
        if re.search(r"transformer[-_]?engine", blob_text, re.I):
            uses_te = True
except Exception as exc:
    warnings.append(f"Image metadata inaccessible ({image_ref}): {exc}")

# 3. Inspect HF Space metadata & small config files
requested_hw = "unknown"
try:
    from huggingface_hub import HfApi, hf_hub_download
    api = HfApi(token=hf_token or None)
    sinfo = api.space_info(space_id)
    rt = getattr(sinfo, "runtime", None)
    if rt and getattr(rt, "hardware", None):
        requested_hw = str(rt.hardware.get("requested") or rt.hardware.get("current") or "unknown")
    for fname in ["README.md", "Dockerfile", "pre-requirements.txt", "requirements.txt", "pyproject.toml", "app.py"]:
        try:
            fp = hf_hub_download(repo_id=space_id, filename=fname, repo_type="space", token=hf_token or None)
            if os.path.getsize(fp) <= 256 * 1024:
                txt = open(fp, "r", errors="ignore").read()
                if not img_cuda:
                    mc = re.search(r"cu(\d{3})|cuda[:\- ]+(\d+\.\d+)", txt, re.I)
                    if mc:
                        if mc.group(1):
                            img_cuda = f"{mc.group(1)[:2]}.{mc.group(1)[2:]}"
                        else:
                            img_cuda = mc.group(2)
                if not img_torch:
                    mt = re.search(r"torch\s*==\s*(\d+\.\d+(?:\.\d+)?)", txt)
                    if mt:
                        img_torch = mt.group(1)
                if re.search(r"flash[-_]?attn", txt, re.I):
                    uses_flash_attn = True
                if re.search(r"transformer[-_]?engine|H100|H200|L40S", txt, re.I):
                    uses_te = True
        except Exception:
            pass
except Exception as exc:
    print(f"[hf4all][info] Space metadata fetch note: {exc}")

def ver_tuple(v):
    try:
        return tuple(int(x) for x in str(v).split(".")[:2])
    except Exception:
        return None

host_cu = ver_tuple(gpu_info["cuda"])
space_cu = ver_tuple(img_cuda)
torch_v = ver_tuple(img_torch)
cc = gpu_info["cc"]

if host_cu and space_cu and host_cu < space_cu:
    warnings.append(f"Host driver CUDA ({gpu_info['cuda']}) is older than Space CUDA ({img_cuda}).")
if cc is not None and cc >= 10.0:
    if (space_cu and space_cu < (12, 8)) or (torch_v and torch_v < (2, 7)):
        warnings.append(f"Blackwell GPU (sm_{int(cc*10)}) typically requires CUDA 12.8+ and Torch 2.7+; Space targets CUDA={img_cuda}, Torch={img_torch}.")
if cc is not None and 8.9 <= cc < 9.0 and space_cu and space_cu < (11, 8):
    warnings.append(f"Ada GPU (sm_89) requires CUDA 11.8+; Space targets CUDA {img_cuda}.")
if cc is not None and cc < 7.0 and space_cu and space_cu >= (12, 0):
    warnings.append(f"Host GPU compute capability {cc} may be dropped by CUDA {img_cuda} / modern Torch.")
if uses_flash_attn and cc is not None and cc < 8.0:
    warnings.append(f"Space uses flash-attn (requires sm_80+), but host GPU is compute capability {cc}.")
if uses_te and cc is not None and cc < 8.9:
    warnings.append(f"Space references transformer-engine or H100/H200/L40S targeting above host sm_{int(cc*10)}.")

vram_floors = {
    "a100-large": 70000, "h100": 75000, "h200": 130000,
    "a10g-large": 22000, "a10g-small": 22000, "l40s": 44000, "l4x1": 22000, "t4-medium": 14000, "t4-small": 14000
}
for tier, floor_mb in vram_floors.items():
    if tier in requested_hw.lower() and gpu_info["vram_mb"] > 0 and gpu_info["vram_mb"] < floor_mb:
        warnings.append(f"Space requests {requested_hw} (~{floor_mb//1024}GB VRAM), host has ~{gpu_info['vram_mb']//1024}GB.")

print(f"[hf4all][gpu] Host GPU: {gpu_info['count']}x {gpu_info['name']} | Driver {gpu_info['driver']} | CUDA {gpu_info['cuda']} | CC {cc or 'n/a'} | VRAM {gpu_info['vram_mb']} MiB")
print(f"[hf4all][target] Space {space_id} | HW={requested_hw} | Image~{image_size_bytes/(1024**3):.2f}GB | CUDA={img_cuda or 'n/a'} | Torch={img_torch or 'n/a'} | flash-attn={uses_flash_attn} | TE={uses_te}")
if warnings:
    for w in warnings:
        print(f"[hf4all][compat-warning] {w}")
    sys.exit(42)
PY
  if (( rc == 42 )); then
    printf 'HF4ALL_PROMPT:COMPAT_CONFIRM Potential GPU/CUDA compatibility warnings detected. Continue anyway? [y/N]\n'
    local ans=""
    IFS= read -r ans || true
    case "$ans" in
      y|Y|yes|YES) note "Continuing despite compatibility warning." ;;
      *) die "Cancelled by user due to GPU compatibility warning." ;;
    esac
  elif (( rc != 0 )); then
    note "Metadata compatibility check encountered an unclassified error (code ${rc}); continuing."
  fi
}

preload_space_models() {
  local space_id="$1"
  local slug="$2"
  local explicit_models="$3"
  local use_xet="$4"

  mkdir -p /opt/hf4all-cache/huggingface/hub
  chmod -R a+rwX /opt/hf4all-cache

  if [[ "$PRELOAD_MODELS" != "1" ]]; then
    note "Model preloading disabled."
    return
  fi

  say "PHASE:REMOTE_SETUP Discovering and preloading Hugging Face models"
  local src_dir="/opt/hf4all-space-source/${slug}"
  local selected_models="$explicit_models"

  if [[ -z "$selected_models" ]]; then
    mkdir -p "$src_dir"
    local detected
    detected="$(/opt/hf4all-venv/bin/python - "$space_id" "$src_dir" <<'PY'
import os, re, sys
from huggingface_hub import HfApi, snapshot_download

space_id, src_dir = sys.argv[1], sys.argv[2]
snapshot_download(
    repo_id=space_id,
    repo_type="space",
    local_dir=src_dir,
    allow_patterns=["*.py", "*.json", "*.yaml", "*.yml", "*.toml", "*.md", "*.txt"],
)

exts = {".py", ".json", ".yaml", ".yml", ".toml", ".md", ".txt"}
candidates = set()
repo_re = re.compile(r'["\']([A-Za-z0-9][A-Za-z0-9._-]*/[A-Za-z0-9][A-Za-z0-9._-]*)["\']')
context_re = re.compile(r'(?:from_pretrained|snapshot_download|model|repo|checkpoint|pipeline|dropdown|choices|weight)', re.I)

for root, dirs, files in os.walk(src_dir):
    dirs[:] = [d for d in dirs if d != ".cache" and not d.startswith(".git")]
    for fn in files:
        if os.path.splitext(fn)[1].lower() not in exts:
            continue
        fp = os.path.join(root, fn)
        try:
            if os.path.getsize(fp) > 2 * 1024 * 1024:
                continue
            txt = open(fp, "r", errors="ignore").read()
        except Exception:
            continue
        for line in txt.splitlines():
            if context_re.search(line) or "from_pretrained" in line or "snapshot_download" in line or "[" in line or ":" in line:
                for m in repo_re.findall(line):
                    if not m.startswith(("http", "www.", "text/", "image/", "application/", "audio/", "video/")):
                        candidates.add(m)

api = HfApi()
valid = []
for cand in sorted(candidates)[:100]:
    try:
        api.model_info(cand)
        valid.append(cand)
    except Exception:
        pass
print(",".join(valid))
PY
)"
    if [[ -n "$detected" ]]; then
      say "Detected model repositories: ${detected}"
      printf 'HF4ALL_PROMPT:MODEL_SELECT Detected models: %s | Press Enter to accept all, or enter comma-separated repos (type none to skip):\n' "$detected"
      local user_choice=""
      IFS= read -r user_choice || true
      if [[ -z "$user_choice" ]]; then
        selected_models="$detected"
      elif [[ "${user_choice,,}" == "none" || "${user_choice,,}" == "skip" ]]; then
        selected_models=""
      else
        selected_models="$user_choice"
      fi
    else
      printf 'HF4ALL_PROMPT:MODEL_SELECT No models auto-detected. Enter comma-separated owner/name repos or leave blank to skip:\n'
      local manual_choice=""
      IFS= read -r manual_choice || true
      selected_models="$manual_choice"
    fi
  fi

  if [[ -z "$selected_models" ]]; then
    note "Skipping model preload."
    return
  fi

  # Validate repos, enforce hard 80 GB cap, and download via hub_download (Xet-first + fallback)
  /opt/hf4all-venv/bin/python - "$selected_models" "$use_xet" "$MAX_MODEL_BYTES" <<'PY'
import os, re, sys
from huggingface_hub import HfApi, snapshot_download

raw_list = sys.argv[1]
use_xet = sys.argv[2] == "1"
max_bytes = int(sys.argv[3])

repos = []
seen = set()
for tok in re.split(r"[\s,]+", raw_list.strip()):
    if not tok:
        continue
    if not re.match(r"^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$", tok):
        print(f"[hf4all][error] Invalid model repository format: {tok}", file=sys.stderr)
        sys.exit(1)
    if tok not in seen:
        seen.add(tok)
        repos.append(tok)

api = HfApi()
os.environ["HF_HOME"] = "/opt/hf4all-cache/huggingface"

def check_model_download_size(repo_id):
    info = api.model_info(repo_id, files_metadata=True)
    total = 0
    for sibling in (info.siblings or []):
        sz = getattr(sibling, "size", None)
        if sz is None:
            raise ValueError(f"Unknown file size for {repo_id}/{getattr(sibling, 'rfilename', '?')}; refusing to exceed hard 80 GB cap.")
        total += int(sz)
    if total > max_bytes:
        raise ValueError(f"Model {repo_id} size ({total/(1024**3):.2f} GB) exceeds hard 80 GB cap ({max_bytes} bytes).")
    return total

def hub_download(repo_id):
    if use_xet:
        try:
            os.environ["HF_XET_HIGH_PERFORMANCE"] = "1"
            os.environ.pop("HF_HUB_DISABLE_XET", None)
            snapshot_download(repo_id=repo_id, cache_dir="/opt/hf4all-cache/huggingface/hub")
            return
        except Exception as exc:
            print(f"[hf4all][info] Xet download failed for {repo_id} ({exc}); retrying with standard Hub download (timeout=300s, max_workers=1)...")
    os.environ.pop("HF_XET_HIGH_PERFORMANCE", None)
    os.environ["HF_HUB_DISABLE_XET"] = "1"
    os.environ["HF_HUB_DOWNLOAD_TIMEOUT"] = "300"
    snapshot_download(repo_id=repo_id, cache_dir="/opt/hf4all-cache/huggingface/hub", max_workers=1)

for r in repos:
    try:
        sz = check_model_download_size(r)
        print(f"[hf4all] Preloading {r} ({sz/(1024**3):.2f} GB)...")
        hub_download(r)
        print(f"[hf4all][info] Preloaded {r}")
    except Exception as exc:
        print(f"[hf4all][error] Refused/failed model {r}: {exc}", file=sys.stderr)
        sys.exit(1)
PY
  chmod -R a+rwX /opt/hf4all-cache
}

write_state() {
  local slug="$1"
  mkdir -p /opt/hf4all-state
  local state_file="/opt/hf4all-state/${slug}.env"
  umask 077
  cat >"$state_file" <<EOF
SPACE_ID=${SPACE_ID}
SLUG=${slug}
BACKEND=${BACKEND}
IMAGE_REF=${IMAGE_REF}
GRADIO_PORT=${GRADIO_PORT}
SHARED_PATH=${SHARED_PATH}
FILES_PORT=${FILES_PORT}
CONTAINER_NAME=hf4all-${slug}
FILES_CONTAINER_NAME=hf4all-files-${slug}
EOF
  chmod 600 "$state_file"
}

install_packages_txt() {
  local pkg_file="$1"
  [[ -f "$pkg_file" ]] || return 0
  local pkgs=()
  while IFS= read -r line || [[ -n "$line" ]]; do
    line="${line%%#*}"
    line="$(printf '%s' "$line" | xargs || true)"
    [[ -z "$line" ]] && continue
    if [[ ! "$line" =~ ^[a-z0-9][a-z0-9+.-]+$ ]]; then
      die "Unsafe Debian package name in packages.txt: $line"
    fi
    pkgs+=("$line")
  done <"$pkg_file"
  if (( ${#pkgs[@]} > 0 )); then
    note "Installing packages.txt entries: ${pkgs[*]}"
    apt_install "${pkgs[@]}"
  fi
}

read_space_metadata() {
  local readme="$1"
  local key="$2"
  [[ -f "$readme" ]] || return 0
  /opt/hf4all-venv/bin/python - "$readme" "$key" <<'PY'
import re, sys
txt = open(sys.argv[1], "r", errors="ignore").read()
key = sys.argv[2]
m = re.match(r"^---\s*\n(.*?)\n---", txt, re.S)
if not m:
    sys.exit(0)
for line in m.group(1).splitlines():
    km = re.match(rf"^\s*{re.escape(key)}\s*:\s*(.+?)\s*$", line)
    if km:
        print(km.group(1).strip().strip('"').strip("'"))
        break
PY
}

install_native_space_dependencies() {
  local src_dir="$1"
  local venv_dir="$2"
  say "PHASE:REMOTE_SETUP Installing native Space system and Python dependencies"
  apt_install python3-dev build-essential pkg-config ffmpeg libgl1 libglib2.0-0 sqlite3 libsqlite3-dev
  install_packages_txt "${src_dir}/packages.txt"

  if [[ ! -x "${venv_dir}/bin/python" ]]; then
    python3 -m venv --system-site-packages "$venv_dir"
  fi
  "${venv_dir}/bin/pip" install --upgrade pip wheel setuptools >/dev/null

  if [[ -f "${src_dir}/pre-requirements.txt" ]]; then
    "${venv_dir}/bin/pip" install -r "${src_dir}/pre-requirements.txt"
  fi

  if [[ -f "${src_dir}/requirements.txt" ]]; then
    local filtered="${src_dir}/.hf4all-requirements.txt"
    grep -Ev '^[[:space:]]*(gradio|spaces)([[:space:]=<>!~;].*)?$' "${src_dir}/requirements.txt" >"$filtered" || true
    if [[ -s "$filtered" ]]; then
      "${venv_dir}/bin/pip" install -r "$filtered"
    fi
  fi

  # Install torch stack if Space imports torch and venv lacks it
  if grep -rnE '(^|[[:space:]])(import|from)[[:space:]]+torch\b' "$src_dir" --include='*.py' >/dev/null 2>&1; then
    if ! "${venv_dir}/bin/python" -c "import torch" >/dev/null 2>&1; then
      note "Installing torch, torchvision, torchaudio into native Space venv"
      "${venv_dir}/bin/pip" install torch torchvision torchaudio
    fi
  fi

  local sdk_ver
  sdk_ver="$(read_space_metadata "${src_dir}/README.md" "sdk_version" || true)"
  if [[ -n "$sdk_ver" && "$sdk_ver" =~ ^[0-9][0-9A-Za-z._+-]*$ ]]; then
    note "Installing pinned gradio==${sdk_ver} and spaces"
    "${venv_dir}/bin/pip" install "gradio==${sdk_ver}" spaces
  else
    note "Installing latest gradio and spaces"
    "${venv_dir}/bin/pip" install gradio spaces
  fi
  "${venv_dir}/bin/pip" check || note "pip check reported non-fatal dependency notices"
}

launch_native_space() {
  local slug="$1"
  local src_dir="/opt/hf4all-spaces/${slug}"
  local venv_dir="${src_dir}/.hf4all-venv"
  local log_dir="/opt/hf4all-logs"
  local log_file="${log_dir}/${slug}.log"
  local pid_file="${log_dir}/${slug}.pid"

  mkdir -p "$src_dir" "$log_dir"
  say "PHASE:REMOTE_SETUP Downloading complete Space source into ${src_dir}"
  /opt/hf4all-venv/bin/python - "$SPACE_ID" "$src_dir" <<'PY'
import sys
from huggingface_hub import snapshot_download
snapshot_download(repo_id=sys.argv[1], repo_type="space", local_dir=sys.argv[2])
PY

  install_native_space_dependencies "$src_dir" "$venv_dir"

  local app_file
  app_file="$(read_space_metadata "${src_dir}/README.md" "app_file" || true)"
  [[ -z "$app_file" ]] && app_file="app.py"
  [[ "$app_file" != /* ]] || die "Unsafe absolute app_file path: $app_file"
  [[ "/$app_file/" != *"/../"* ]] || die "Unsafe traversal in app_file: $app_file"
  [[ "$app_file" =~ ^[A-Za-z0-9._/-]+$ ]] || die "Unsafe characters in app_file: $app_file"
  [[ -f "${src_dir}/${app_file}" ]] || die "Space entry file not found: ${src_dir}/${app_file}"

  if [[ -f "$pid_file" ]]; then
    local old_pid
    old_pid="$(cat "$pid_file" 2>/dev/null || true)"
    if [[ -n "$old_pid" && "$old_pid" =~ ^[0-9]+$ ]] && kill -0 "$old_pid" 2>/dev/null; then
      note "Stopping previous native Space PID ${old_pid}"
      kill "$old_pid" 2>/dev/null || true
      sleep 1
      kill -9 "$old_pid" 2>/dev/null || true
    fi
  fi

  if [[ -n "$SHARED_PATH" && -n "$FILES_PORT" ]]; then
    mkdir -p "$SHARED_PATH"
  fi

  say "PHASE:STARTING_SERVICE Starting native Space ${SPACE_ID} on 127.0.0.1:${GRADIO_PORT}"
  (
    cd "$src_dir"
    export GRADIO_SERVER_NAME="127.0.0.1"
    export GRADIO_SERVER_PORT="$GRADIO_PORT"
    export HF_HOME="/opt/hf4all-cache/huggingface"
    export HF_HUB_DOWNLOAD_TIMEOUT="300"
    export PYTHONUNBUFFERED="1"
    if [[ "$USE_XET" == "1" ]]; then
      export HF_XET_HIGH_PERFORMANCE="1"
      unset HF_HUB_DISABLE_XET || true
    else
      export HF_HUB_DISABLE_XET="1"
      unset HF_XET_HIGH_PERFORMANCE || true
    fi
    export HF_TOKEN="${HF_TOKEN:-}"
    if [[ -n "${CIVITAI_TOKEN:-}" ]]; then
      export CIVITAI_TOKEN="${CIVITAI_TOKEN}"
    fi
    nohup "${venv_dir}/bin/python" "$app_file" >"$log_file" 2>&1 </dev/null &
    printf '%s\n' "$!" >"$pid_file"
  )
  unset HF_TOKEN CIVITAI_TOKEN || true
  write_state "$slug"

  if [[ -n "$SHARED_PATH" && -n "$FILES_PORT" ]]; then
    start_native_file_browser "$SHARED_PATH" "$FILES_PORT"
  fi

  local space_pid
  space_pid="$(cat "$pid_file")"
  say "PHASE:WAITING_FOR_READY Waiting for Gradio on http://127.0.0.1:${GRADIO_PORT} (timeout ${HF4ALL_READY_TIMEOUT}s)"
  local rc=0
  wait_for_http "http://127.0.0.1:${GRADIO_PORT}/" "$HF4ALL_READY_TIMEOUT" "$space_pid" "" || rc=$?
  if (( rc != 0 )); then
    say "Native Space exited or timed out (code ${rc}). Last 120 log lines:"
    tail -n 120 "$log_file" 2>/dev/null || true
    die "Native Space failed to become ready."
  fi
  printf 'HF4ALL_READY http://127.0.0.1:%s\n' "$GRADIO_PORT"
}

docker_daemon_ready() {
  docker info >/dev/null 2>&1
}

start_docker_daemon() {
  if docker_daemon_ready; then return 0; fi
  systemctl start docker >/dev/null 2>&1 || service docker start >/dev/null 2>&1 || true
  if ! docker_daemon_ready; then
    nohup dockerd >/var/log/hf4all-dockerd.log 2>&1 </dev/null &
  fi
  local i=0
  while (( i < 30 )); do
    if docker_daemon_ready; then return 0; fi
    sleep 1
    i=$((i + 1))
  done
  say "Docker daemon failed to start. Diagnostics:"
  tail -n 60 /var/log/hf4all-dockerd.log 2>/dev/null || true
  journalctl -u docker -n 40 --no-pager 2>/dev/null || true
  die "Docker daemon is not responding."
}

restart_docker_daemon() {
  systemctl restart docker >/dev/null 2>&1 || service docker restart >/dev/null 2>&1 || true
  start_docker_daemon
}

add_nvidia_container_repo() {
  curl -fsSL https://nvidia.github.io/libnvidia-container/gpgkey \
    | gpg --dearmor --yes -o /usr/share/keyrings/nvidia-container-toolkit-keyring.gpg
  curl -s -L https://nvidia.github.io/libnvidia-container/stable/deb/nvidia-container-toolkit.list \
    | sed 's#deb https://#deb [signed-by=/usr/share/keyrings/nvidia-container-toolkit-keyring.gpg] https://#g' \
    > /etc/apt/sources.list.d/nvidia-container-toolkit.list
  apt-get update -qq
}

ensure_nvidia_runtime() {
  if ! dpkg -s nvidia-docker2 >/dev/null 2>&1 && ! dpkg -s nvidia-container-toolkit >/dev/null 2>&1; then
    if apt-cache show nvidia-docker2 >/dev/null 2>&1; then
      apt_install nvidia-docker2
    else
      add_nvidia_container_repo
      apt_install nvidia-container-toolkit
    fi
  fi
  if have nvidia-ctk; then
    nvidia-ctk runtime configure --runtime=docker >/dev/null 2>&1 || true
  fi
  restart_docker_daemon
}

ensure_docker() {
  say "PHASE:REMOTE_SETUP Ensuring Docker and NVIDIA Container Toolkit"
  if ! have docker; then
    apt_install docker.io
  fi
  ensure_nvidia_runtime
}

install_container_network_shim() {
  mkdir -p /opt/hf4all-site
  cat >/opt/hf4all-site/sitecustomize.py <<'PY'
import importlib, os, socket, sys

# Chain existing sitecustomize if present outside /opt/hf4all-site
_orig_path = list(sys.path)
try:
    sys.path = [p for p in _orig_path if os.path.abspath(p) != "/opt/hf4all-site"]
    try:
        importlib.import_module("sitecustomize")
    except Exception:
        pass
finally:
    sys.path = _orig_path

_TARGET_PORT = int(os.environ.get("GRADIO_SERVER_PORT", "7860"))
_LOOPBACK = {"127.0.0.1", "localhost", "::1"}

_orig_bind = socket.socket.bind
if not getattr(_orig_bind, "_hf4all_wrapped", False):
    def _hf4all_bind(self, address):
        try:
            if isinstance(address, tuple) and len(address) >= 2:
                host, port = address[0], address[1]
                if port == _TARGET_PORT and host in _LOOPBACK:
                    address = ("0.0.0.0", port) + address[2:]
        except Exception:
            pass
        return _orig_bind(self, address)
    _hf4all_bind._hf4all_wrapped = True
    socket.socket.bind = _hf4all_bind

def _wrap_gradio_module(mod):
    blocks = getattr(mod, "Blocks", None)
    if blocks is None:
        return
    launch = getattr(blocks, "launch", None)
    if launch is None or getattr(launch, "_hf4all_wrapped", False):
        return
    def _hf4all_launch(self, *args, **kwargs):
        if kwargs.get("server_name") in _LOOPBACK or "server_name" not in kwargs:
            kwargs["server_name"] = "0.0.0.0"
        if kwargs.get("node_server_name") in _LOOPBACK:
            kwargs["node_server_name"] = "0.0.0.0"
        return launch(self, *args, **kwargs)
    _hf4all_launch._hf4all_wrapped = True
    blocks.launch = _hf4all_launch

if "gradio" in sys.modules:
    _wrap_gradio_module(sys.modules["gradio"])

import builtins
_orig_import = builtins.__import__
if not getattr(_orig_import, "_hf4all_wrapped", False):
    def _hf4all_import(name, globals=None, locals=None, fromlist=(), level=0):
        mod = _orig_import(name, globals, locals, fromlist, level)
        if name == "gradio" or name.startswith("gradio."):
            if "gradio" in sys.modules:
                _wrap_gradio_module(sys.modules["gradio"])
        return mod
    _hf4all_import._hf4all_wrapped = True
    builtins.__import__ = _hf4all_import
PY
}

compatibility_failure() {
  local logs="$1"
  if printf '%s' "$logs" | grep -qiE 'no kernel image is available|sm_[0-9]+|CUDA capability|CUDA error|CUBLAS_STATUS|cudnn|Float8|FP8|driver version is insufficient|out of memory|CUDA out of memory'; then
    say "[hf4all][compat-diagnosis] Container exited with a GPU/CUDA/architecture/cuDNN/Float8/OOM compatibility signature."
    say "[hf4all][compat-diagnosis] Try a different GPU tier, a matching CUDA container build, or Native mode."
    return 0
  fi
  return 1
}

start_file_browser() {
  local slug="$1"
  local host_data="$2"
  local files_port="$3"
  local container="hf4all-files-${slug}"
  say "PHASE:STARTING_SERVICE Starting Docker Copyparty file browser on 127.0.0.1:${files_port}"
  docker rm -f "$container" >/dev/null 2>&1 || true
  docker run -d \
    --name "$container" \
    --restart unless-stopped \
    -p "127.0.0.1:${files_port}:3923" \
    -v "${host_data}:/w" \
    ghcr.io/9001/copyparty-ac:latest \
    -p 3923 -v /w::A >/dev/null
  local rc=0
  wait_for_http "http://127.0.0.1:${files_port}/" 30 "" "$container" || rc=$?
  if (( rc != 0 )); then
    docker logs --tail 80 "$container" 2>&1 || true
    die "Docker Copyparty file browser failed to start."
  fi
}

launch_docker() {
  local slug="$1"
  local container="hf4all-${slug}"
  ensure_docker

  if [[ "$IMAGE_REF" == registry.hf.space/* ]] && [[ -n "${HF_TOKEN:-}" ]]; then
    printf '%s' "$HF_TOKEN" | docker login registry.hf.space -u hf --password-stdin >/dev/null
  fi

  say "PHASE:REMOTE_SETUP Pulling Space container image ${IMAGE_REF}"
  docker pull --platform linux/amd64 "$IMAGE_REF"

  local host_data=""
  local data_mount_args=()
  if [[ -n "$SHARED_PATH" ]]; then
    validate_file_share "$SHARED_PATH" "${FILES_PORT:-3923}"
    local path_key
    path_key="$(printf '%s' "$SHARED_PATH" | sha256sum | cut -c1-12)"
    host_data="/opt/hf4all-data/${slug}/${path_key}"
    mkdir -p "$host_data"
    if [[ -z "$(ls -A "$host_data" 2>/dev/null || true)" ]]; then
      note "Seeding empty host persistence folder ${host_data} from ${SHARED_PATH}"
      local seed_id
      seed_id="$(docker create --platform linux/amd64 "$IMAGE_REF")"
      docker cp "${seed_id}:${SHARED_PATH}/." "$host_data/" >/dev/null 2>&1 || true
      docker rm -f "$seed_id" >/dev/null 2>&1 || true
    else
      note "Reusing existing host persistence folder ${host_data}"
    fi
    data_mount_args=(-v "${host_data}:${SHARED_PATH}")
  fi

  install_container_network_shim

  say "PHASE:REMOTE_SETUP Running disposable CUDA execution probe"
  local need_torch_install="0"
  local probe_out=""
  local probe_rc=0
  probe_out="$(docker run --rm --platform linux/amd64 --gpus all "$IMAGE_REF" bash -lc '
    command -v python3 >/dev/null 2>&1 || { echo "MISSING_PYTHON3"; exit 10; }
    python3 - <<PY
import sys
try:
    import torch
except ImportError:
    print("TORCH_ABSENT")
    sys.exit(20)
print(f"torch={torch.__version__} torch_cuda={torch.version.cuda} cuda_avail={torch.cuda.is_available()}")
if not torch.cuda.is_available():
    sys.exit(30)
print(f"device={torch.cuda.get_device_name(0)} cc={torch.cuda.get_device_capability(0)}")
x = torch.ones((64, 64), device="cuda")
y = (x @ x).sum().item()
assert y > 0
print("kernel_test=ok")
PY
  ' 2>&1)" || probe_rc=$?

  printf '%s\n' "$probe_out"
  if (( probe_rc == 10 )); then
    die "Container image lacks python3."
  elif (( probe_rc == 20 )); then
    note "Torch absent in container image; will install inside running container."
    need_torch_install="1"
  elif (( probe_rc != 0 )); then
    printf 'HF4ALL_PROMPT:COMPAT_CONFIRM CUDA kernel test failed inside container. Continue anyway? [y/N]\n'
    local ans=""
    IFS= read -r ans || true
    case "$ans" in
      y|Y|yes|YES) note "Continuing after CUDA probe failure." ;;
      *) die "Cancelled after CUDA execution probe failure." ;;
    esac
  fi

  docker rm -f "$container" >/dev/null 2>&1 || true

  local xet_env_args=()
  if [[ "$USE_XET" == "1" ]]; then
    xet_env_args=(-e "HF_XET_HIGH_PERFORMANCE=1")
  else
    xet_env_args=(-e "HF_HUB_DISABLE_XET=1")
  fi
  local civitai_args=()
  if [[ -n "${CIVITAI_TOKEN:-}" ]]; then
    civitai_args=(-e "CIVITAI_TOKEN=${CIVITAI_TOKEN}")
  fi

  say "PHASE:STARTING_SERVICE Starting Docker Space container ${container} on 127.0.0.1:${GRADIO_PORT}"
  docker run -d \
    --name "$container" \
    --platform linux/amd64 \
    --gpus all \
    -p "127.0.0.1:${GRADIO_PORT}:7860" \
    -v /opt/hf4all-site:/opt/hf4all-site:ro \
    -v /opt/hf4all-cache/huggingface:/hf-cache \
    "${data_mount_args[@]}" \
    -e PYTHONUNBUFFERED=1 \
    -e HF_HOME=/hf-cache \
    -e HF_HUB_DOWNLOAD_TIMEOUT=300 \
    -e GRADIO_SERVER_NAME=0.0.0.0 \
    -e GRADIO_SERVER_PORT=7860 \
    -e "HF_TOKEN=${HF_TOKEN:-}" \
    -e "HF4ALL_INSTALL_TORCH=${need_torch_install}" \
    "${xet_env_args[@]}" \
    "${civitai_args[@]}" \
    "$IMAGE_REF" \
    bash -lc '
      set -e
      command -v python3 >/dev/null 2>&1
      if [ "${HF4ALL_INSTALL_TORCH:-0}" = "1" ]; then
        pip install --no-cache-dir torch torchvision torchaudio
      fi
      python3 -c "import torch; print(f\"[hf4all][gpu] Container Torch {torch.__version__} CUDA {torch.version.cuda} avail={torch.cuda.is_available()}\")" || true
      export PYTHONPATH="/opt/hf4all-site:${PYTHONPATH:-}"
      exec python3 app.py
    ' >/dev/null

  unset HF_TOKEN CIVITAI_TOKEN || true
  write_state "$slug"

  if [[ -n "$SHARED_PATH" && -n "$FILES_PORT" && -n "$host_data" ]]; then
    start_file_browser "$slug" "$host_data" "$FILES_PORT"
  fi

  say "PHASE:WAITING_FOR_READY Waiting for Space UI on http://127.0.0.1:${GRADIO_PORT} (timeout ${HF4ALL_READY_TIMEOUT}s)"
  docker logs -f --tail 40 "$container" 2>&1 &
  LOG_FOLLOWER_PID=$!

  local rc=0
  wait_for_http "http://127.0.0.1:${GRADIO_PORT}/" "$HF4ALL_READY_TIMEOUT" "" "$container" || rc=$?
  cleanup_logs
  LOG_FOLLOWER_PID=""

  if (( rc != 0 )); then
    local tail240
    tail240="$(docker logs --tail 240 "$container" 2>&1 || true)"
    if ! compatibility_failure "$tail240"; then
      printf '%s\n' "$tail240" | tail -n 120
    fi
    die "Space container failed to become ready (code ${rc})."
  fi
  printf 'HF4ALL_READY http://127.0.0.1:%s\n' "$GRADIO_PORT"
}

# --- Main flow ---
need_root

[[ "$BACKEND" == "native" || "$BACKEND" == "docker" ]] || die "Backend must be native or docker."
[[ "$USE_XET" == "0" || "$USE_XET" == "1" ]] || die "USE_XET must be 0 or 1."

SLUG="$(safe_slug "$SPACE_ID")"

if [[ -z "$SPACE_ID" ]]; then
  # File Manager Only branch: exits before HF, GPU, model, Civitai, Docker, and Space phases
  [[ -n "$SHARED_PATH" && -n "$FILES_PORT" ]] || die "File Manager Only mode requires SHARED_PATH and FILES_PORT."
  validate_file_share "$SHARED_PATH" "$FILES_PORT"
  ensure_base_tools 1
  start_native_file_browser "$SHARED_PATH" "$FILES_PORT"
  write_state "$SLUG"
  printf 'HF4ALL_FILES_READY http://127.0.0.1:%s\n' "$FILES_PORT"
  exit 0
fi

if [[ "$BACKEND" == "docker" && -z "$IMAGE_REF" ]]; then
  die "Docker backend requires a nonblank IMAGE_REF."
fi
[[ -z "$GRADIO_PORT" ]] && GRADIO_PORT="7860"

ensure_base_tools 0
ensure_hf_cli
ensure_hf_login

HF_TOKEN="$(/opt/hf4all-venv/bin/python -c 'from huggingface_hub import get_token; print(get_token() or "")')"
export HF_TOKEN

if [[ "$BACKEND" == "native" ]]; then
  have nvidia-smi || die "Native mode requires nvidia-smi on the host."
  nvidia-smi --query-gpu=name,driver_version,memory.total --format=csv,noheader | while IFS= read -r line; do
    printf '[hf4all][gpu] Host GPU: %s\n' "$line"
  done
else
  check_space_gpu_compatibility "$SPACE_ID" "$IMAGE_REF"
fi

preload_space_models "$SPACE_ID" "$SLUG" "$MODEL_REPOS" "$USE_XET"

CIVITAI_TOKEN="$(read_token 'HF4ALL_PROMPT:CIVITAI_TOKEN' 'Optional Civitai API token (leave blank to skip):')"
if [[ -n "$CIVITAI_TOKEN" ]]; then
  export CIVITAI_TOKEN
else
  unset CIVITAI_TOKEN || true
fi

if [[ "$BACKEND" == "native" ]]; then
  launch_native_space "$SLUG"
else
  launch_docker "$SLUG"
fi
