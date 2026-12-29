#!/usr/bin/env bash
set -euo pipefail

E2E_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$E2E_DIR/../.." && pwd)"
VENV_DIR="$E2E_DIR/.venv"
HOMELAB_PY="$PROJECT_ROOT/homelab-api/.venv/bin/python"

export JAVA_HOME="${JAVA_HOME:-$HOME/Android/jdk-17}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"
export PATH="$HOME/.local/bin:$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"

TIER="all"
NO_ADB=0
EXTRA_ARGS=()

set_tier() {
  local val="$1"
  case "$val" in
    1|tier1) TIER="tier1" ;;
    2|tier2) TIER="tier2" ;;
    3|tier3) TIER="tier3" ;;
    4|tier4) TIER="tier4" ;;
    all) TIER="all" ;;
    selfcheck) TIER="selfcheck" ;;
    *)
      echo "Unknown tier: '$val'. Expected one of: 1|2|3|4|tier1|tier2|tier3|tier4|all|selfcheck" >&2
      exit 2
      ;;
  esac
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    tier1|tier2|tier3|tier4|all|selfcheck)
      TIER="$1"
      shift
      ;;
    --selfcheck)
      TIER="selfcheck"
      shift
      ;;
    --tier)
      [[ $# -ge 2 ]] || { echo "Missing value for --tier" >&2; exit 2; }
      set_tier "$2"
      shift 2
      ;;
    --tier=*)
      val="${1#--tier=}"
      [[ -n "$val" ]] || { echo "Missing value for --tier=" >&2; exit 2; }
      set_tier "$val"
      shift
      ;;
    --no-adb)
      NO_ADB=1
      shift
      ;;
    --require-adb)
      export E2E_REQUIRE_ADB=1
      shift
      ;;
    --skip-gradle)
      export E2E_SKIP_GRADLE=1
      shift
      ;;
    -h|--help)
      cat <<'EOF'
Usage: ./tests/e2e/run_e2e.sh [tier1|tier2|tier3|tier4|all|selfcheck] [OPTIONS] [-- <pytest args>]

Options:
  --tier <1|2|3|4|all|selfcheck>   Select tier to execute (default: all)
  --tier=<1|2|3|4|all|selfcheck>   Select tier using equals syntax
  --selfcheck                      Run harness self-check & collection threshold check
  --no-adb                         Exclude @pytest.mark.adb tests
  --require-adb                    Fail if no ADB device is attached
  --skip-gradle                    Reuse existing Gradle test XML & debug APK outputs
  -- <pytest args>                 Pass additional arguments to pytest
EOF
      exit 0
      ;;
    --)
      shift
      EXTRA_ARGS+=("$@")
      break
      ;;
    -*)
      echo "Unknown option: '$1' (pass pytest options after '--'; run --help for usage)" >&2
      exit 2
      ;;
    *)
      echo "Unknown argument: '$1' (expected tier or '-- <pytest args>'; run --help for usage)" >&2
      exit 2
      ;;
  esac
done

bootstrap_python() {
  local venv_py="$VENV_DIR/bin/python"
  if [[ -x "$venv_py" ]] && "$venv_py" -c "import pytest, PIL" >/dev/null 2>&1; then
    echo "$venv_py"
    return 0
  fi

  local uv_bin=""
  if command -v uv >/dev/null 2>&1; then
    uv_bin="$(command -v uv)"
  elif [[ -x "$HOME/.local/bin/uv" ]]; then
    uv_bin="$HOME/.local/bin/uv"
  fi

  if [[ -n "$uv_bin" ]]; then
    local sys_py
    sys_py="$(command -v python3 || echo /usr/bin/python3)"
    if [[ ! -x "$venv_py" ]]; then
      "$uv_bin" venv --python "$sys_py" --system-site-packages "$VENV_DIR" >/dev/null
    fi
    if ! "$venv_py" -c "import pytest, PIL, zeroconf, dbus_next" >/dev/null 2>&1; then
      if ! "$uv_bin" pip install --python "$venv_py" pytest pillow zeroconf dbus-next >/dev/null 2>&1; then
        "$uv_bin" pip install --python "$venv_py" --offline pytest >/dev/null 2>&1 || true
      fi
    fi
    if "$venv_py" -c "import pytest" >/dev/null 2>&1; then
      echo "$venv_py"
      return 0
    fi
  fi

  if [[ -x "$HOMELAB_PY" ]] && "$HOMELAB_PY" -c "import pytest" >/dev/null 2>&1; then
    echo "$HOMELAB_PY"
    return 0
  fi

  echo "ERROR: Could not find or bootstrap a Python environment with pytest." >&2
  return 1
}

PY_BIN="$(bootstrap_python)"
export PYTHONPATH="$PROJECT_ROOT/media-agent:$E2E_DIR:${PYTHONPATH:-}"
# Ensure system site-packages (e.g. PIL on Ubuntu/Debian) remain reachable if fallback venv used
SYS_DIST="$("$PY_BIN" -c 'import sys; print("/usr/lib/python3/dist-packages")' 2>/dev/null || true)"
if [[ -d "$SYS_DIST" ]] && [[ ":$PYTHONPATH:" != *":$SYS_DIST:"* ]]; then
  export PYTHONPATH="$PYTHONPATH:$SYS_DIST"
fi

run_pytest() {
  local marker_expr="$1"
  shift || true
  local args=(-c "$E2E_DIR/pyproject.toml" -m "$marker_expr" -v)
  if [[ ${#EXTRA_ARGS[@]} -gt 0 ]]; then
    args+=("${EXTRA_ARGS[@]}")
  fi
  (cd "$E2E_DIR" && "$PY_BIN" -m pytest "${args[@]}")
}

case "$TIER" in
  selfcheck)
    echo "[E2E] Running selfcheck suite..."
    run_pytest "selfcheck"
    echo "[E2E] Checking collected test count across Tiers 1-4..."
    COLLECT_OUT="$(cd "$E2E_DIR" && "$PY_BIN" -m pytest -c "$E2E_DIR/pyproject.toml" --collect-only -q -m "tier1 or tier2 or tier3 or tier4")"
    echo "$COLLECT_OUT" | tail -n 5
    COUNT="$(echo "$COLLECT_OUT" | grep -E '^[0-9]+ tests? collected' | awk '{print $1}' || true)"
    if [[ -z "$COUNT" ]]; then
      COUNT="$(echo "$COLLECT_OUT" | grep -oE '[0-9]+/[0-9]+ tests? collected' | head -n1 | cut -d/ -f1 || true)"
    fi
    if [[ -z "$COUNT" ]] || [[ "$COUNT" -lt 225 ]]; then
      echo "ERROR: Expected >= 225 collected tests across Tiers 1-4, got '${COUNT:-0}'." >&2
      exit 1
    fi
    echo "[E2E] Selfcheck PASSED ($COUNT tests collected across Tiers 1-4)."
    ;;
  tier1|tier2|tier3)
    run_pytest "$TIER"
    ;;
  tier4)
    if [[ "$NO_ADB" -eq 1 ]]; then
      run_pytest "tier4 and not adb"
    else
      run_pytest "tier4"
    fi
    ;;
  all)
    echo "[E2E] Running Tier 1..."
    run_pytest "tier1"
    echo "[E2E] Running Tier 2..."
    run_pytest "tier2"
    echo "[E2E] Running Tier 3..."
    run_pytest "tier3"
    echo "[E2E] Running Tier 4..."
    if [[ "$NO_ADB" -eq 1 ]]; then
      run_pytest "tier4 and not adb"
    else
      run_pytest "tier4"
    fi
    echo "[E2E] All 4 E2E tiers PASSED."
    ;;
esac
