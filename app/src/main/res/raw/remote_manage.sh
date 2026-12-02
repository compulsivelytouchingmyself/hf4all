#!/usr/bin/env bash
set -Eeuo pipefail

# HF4All Remote Management Script (matches hf4all.sh doctor/status/logs/stop/restart/bucket/sync_back)
CMD="${1:-}"
shift || true

have() { command -v "$1" >/dev/null 2>&1; }
say()  { printf '[hf4all] %s\n' "$*"; }
die()  { printf '[hf4all][error] %s\n' "$*" >&2; exit 1; }

doctor_cmd() {
  say "Kernel: $(uname -srm)"
  say "PID 1 / Init: $(ps -p 1 -o comm= 2>/dev/null || echo unknown)"
  for bin in nvidia-smi docker nvidia-ctk nvcc python3 curl jq hf-mount; do
    if have "$bin"; then
      printf '  [OK] %s (%s)\n' "$bin" "$(command -v "$bin")"
    else
      printf '  [--] %s (not found)\n' "$bin"
    fi
  done
  if [[ -x /opt/hf4all-venv/bin/hf ]]; then
    printf '  [OK] hf (/opt/hf4all-venv/bin/hf)\n'
  elif have hf; then
    printf '  [OK] hf (%s)\n' "$(command -v hf)"
  else
    printf '  [--] hf (not found)\n'
  fi
  if have nvidia-smi; then
    say "GPUs:"
    nvidia-smi --query-gpu=name,driver_version,memory.total --format=csv,noheader 2>/dev/null || true
  fi
  if have docker; then
    if docker info >/dev/null 2>&1; then
      say "Docker daemon: READY"
    else
      say "Docker daemon: NOT RUNNING"
    fi
  fi
}

status_cmd() {
  local backend="${1:-docker}"
  local slug="${2:-standalone}"
  local gradio_port="${3:-7860}"
  local files_port="${4:-}"
  if [[ "$backend" == "docker" ]]; then
    local c1="hf4all-${slug}"
    local c2="hf4all-files-${slug}"
    docker ps -a --filter "name=^/${c1}$" --format 'Space: {{.Names}} | {{.Status}} | {{.Ports}} | {{.Image}}' 2>/dev/null || true
    if [[ -n "$files_port" ]]; then
      docker ps -a --filter "name=^/${c2}$" --format 'Files: {{.Names}} | {{.Status}} | {{.Ports}} | {{.Image}}' 2>/dev/null || true
    fi
  else
    local pid_file="/opt/hf4all-logs/${slug}.pid"
    if [[ -f "$pid_file" ]]; then
      local pid
      pid="$(cat "$pid_file" 2>/dev/null || true)"
      if [[ -n "$pid" && "$pid" =~ ^[0-9]+$ ]] && kill -0 "$pid" 2>/dev/null; then
        say "Native Space PID ${pid}: RUNNING (port ${gradio_port})"
      else
        say "Native Space PID ${pid:-none}: STOPPED"
      fi
    else
      say "Native Space: no PID file for ${slug}"
    fi
    if [[ -n "$files_port" && -f /opt/hf4all-files/copyparty.pid ]]; then
      local fpid
      fpid="$(cat /opt/hf4all-files/copyparty.pid 2>/dev/null || true)"
      if [[ -n "$fpid" && "$fpid" =~ ^[0-9]+$ ]] && kill -0 "$fpid" 2>/dev/null; then
        say "Native Files PID ${fpid}: RUNNING (port ${files_port})"
      else
        say "Native Files: STOPPED"
      fi
    fi
  fi
}

logs_cmd() {
  local backend="${1:-docker}"
  local slug="${2:-standalone}"
  if [[ "$backend" == "docker" ]]; then
    docker logs -f --tail 200 "hf4all-${slug}" 2>&1
  else
    local lf="/opt/hf4all-logs/${slug}.log"
    [[ -f "$lf" ]] || lf="/opt/hf4all-files/copyparty.log"
    tail -n 200 -f "$lf" 2>&1
  fi
}

stop_cmd() {
  local backend="${1:-docker}"
  local slug="${2:-standalone}"
  local stop_files="${3:-0}"
  if [[ "$backend" == "docker" ]]; then
    docker stop "hf4all-${slug}" 2>/dev/null && say "Stopped container hf4all-${slug} (cache & data preserved)." || say "Space container not running."
    if [[ "$stop_files" == "1" ]]; then
      docker stop "hf4all-files-${slug}" 2>/dev/null && say "Stopped file browser hf4all-files-${slug}." || true
    fi
  else
    local pid_file="/opt/hf4all-logs/${slug}.pid"
    if [[ -f "$pid_file" ]]; then
      local pid
      pid="$(cat "$pid_file" 2>/dev/null || true)"
      if [[ -n "$pid" && "$pid" =~ ^[0-9]+$ ]] && kill -0 "$pid" 2>/dev/null; then
        local cmdline
        cmdline="$(tr '\0' ' ' < "/proc/${pid}/cmdline" 2>/dev/null || true)"
        if [[ "$cmdline" == *"/opt/hf4all-spaces/${slug}"* || "$cmdline" == *"python"* ]]; then
          kill "$pid" 2>/dev/null || true
          say "Stopped native Space PID ${pid}."
        else
          say "PID ${pid} does not match expected Space process; skipped."
        fi
      fi
    fi
    if [[ "$stop_files" == "1" && -f /opt/hf4all-files/copyparty.pid ]]; then
      local fpid
      fpid="$(cat /opt/hf4all-files/copyparty.pid 2>/dev/null || true)"
      if [[ -n "$fpid" && "$fpid" =~ ^[0-9]+$ ]] && kill -0 "$fpid" 2>/dev/null; then
        kill "$fpid" 2>/dev/null || true
        say "Stopped native file browser PID ${fpid}."
      fi
    fi
  fi
}

restart_cmd() {
  local backend="${1:-docker}"
  local slug="${2:-standalone}"
  local gradio_port="${3:-7860}"
  if [[ "$backend" == "docker" ]]; then
    docker restart "hf4all-${slug}" >/dev/null
    say "Restarted container hf4all-${slug}; polling readiness..."
  else
    stop_cmd native "$slug" 0
    local src_dir="/opt/hf4all-spaces/${slug}"
    local venv_dir="${src_dir}/.hf4all-venv"
    local log_file="/opt/hf4all-logs/${slug}.log"
    local pid_file="/opt/hf4all-logs/${slug}.pid"
    local app_file="app.py"
    if [[ -f "${src_dir}/README.md" && -x /opt/hf4all-venv/bin/python ]]; then
      local parsed
      parsed="$(/opt/hf4all-venv/bin/python - "${src_dir}/README.md" <<'PY'
import re, sys
txt = open(sys.argv[1], "r", errors="ignore").read()
m = re.match(r"^---\s*\n(.*?)\n---", txt, re.S)
if m:
    for l in m.group(1).splitlines():
        km = re.match(r"^\s*app_file\s*:\s*(.+?)\s*$", l)
        if km:
            print(km.group(1).strip().strip('"').strip("'"))
            break
PY
)"
      [[ -n "$parsed" ]] && app_file="$parsed"
    fi
    (
      cd "$src_dir"
      export GRADIO_SERVER_NAME="127.0.0.1"
      export GRADIO_SERVER_PORT="$gradio_port"
      export HF_HOME="/opt/hf4all-cache/huggingface"
      export HF_HUB_DOWNLOAD_TIMEOUT="300"
      export PYTHONUNBUFFERED="1"
      nohup "${venv_dir}/bin/python" "$app_file" >"$log_file" 2>&1 </dev/null &
      printf '%s\n' "$!" >"$pid_file"
    )
    say "Restarted native Space (${app_file}); polling readiness..."
  fi
  local elapsed=0
  while (( elapsed < 180 )); do
    if curl -fsS --max-time 3 "http://127.0.0.1:${gradio_port}/" >/dev/null 2>&1; then
      printf 'HF4ALL_READY http://127.0.0.1:%s\n' "$gradio_port"
      return 0
    fi
    sleep 2
    elapsed=$((elapsed + 2))
  done
  die "Service did not become ready on port ${gradio_port} after restart."
}

prepare_bucket() {
  local bucket_id="${1:-}"
  local host_data="${2:-}"
  [[ -n "$bucket_id" && -n "$host_data" ]] || die "Bucket ID and host data path are required."
  mkdir -p "$host_data"
  if have hf-mount; then
    say "Mounting Hugging Face Bucket ${bucket_id} live at ${host_data} via hf-mount"
    hf-mount "hf://buckets/${bucket_id}" "$host_data"
    say "BUCKET_MODE:LIVE_MOUNT"
  else
    say "hf-mount unavailable; performing staged sync from hf://buckets/${bucket_id} to ${host_data}"
    /opt/hf4all-venv/bin/hf buckets sync "hf://buckets/${bucket_id}" "$host_data"
    say "BUCKET_MODE:STAGED_SYNC (later writes require Sync Back)"
  fi
}

sync_back_cmd() {
  local bucket_id="${1:-}"
  local host_data="${2:-}"
  [[ -n "$bucket_id" && -n "$host_data" ]] || die "Bucket ID and host data path are required."
  if ! /opt/hf4all-venv/bin/python -c 'from huggingface_hub import HfApi, get_token; t=get_token(); assert t; HfApi(token=t).whoami()' >/dev/null 2>&1; then
    printf 'HF4ALL_PROMPT:HF_TOKEN Enter Hugging Face token for Bucket sync back:\n'
    local tok=""
    IFS= read -r -s tok || true
    printf '\n'
    [[ -n "$tok" ]] || die "Token required for Bucket sync back."
    HF_LOGIN_TOKEN="$tok" /opt/hf4all-venv/bin/python -c 'import os; from huggingface_hub import login; login(token=os.environ["HF_LOGIN_TOKEN"], add_to_git_credential=False)'
    unset tok
  fi
  say "Syncing ${host_data} -> hf://buckets/${bucket_id}"
  /opt/hf4all-venv/bin/hf buckets sync "$host_data" "hf://buckets/${bucket_id}"
  say "BUCKET_SYNC_COMPLETE"
}

case "$CMD" in
  doctor) doctor_cmd "$@" ;;
  status) status_cmd "$@" ;;
  logs) logs_cmd "$@" ;;
  stop) stop_cmd "$@" ;;
  restart) restart_cmd "$@" ;;
  prepare_bucket) prepare_bucket "$@" ;;
  sync_back) sync_back_cmd "$@" ;;
  *) die "Unknown management command: $CMD" ;;
esac
