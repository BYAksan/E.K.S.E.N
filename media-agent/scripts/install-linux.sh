#!/usr/bin/env bash
set -euo pipefail

AGENT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VENV_DIR="${AGENT_DIR}/.venv"
SYSTEMD_USER_DIR="${HOME}/.config/systemd/user"
SERVICE_FILE="${SYSTEMD_USER_DIR}/vision-media-agent.service"
CONFIG_FILE="${HOME}/.config/vision-media-agent/config.json"

echo "Installing E.K.S.E.N Media Agent in ${AGENT_DIR}..."

if command -v uv >/dev/null 2>&1; then
    if [[ ! -x "${VENV_DIR}/bin/python" ]]; then
        uv venv "${VENV_DIR}" --python python3
    fi
    uv pip install --python "${VENV_DIR}/bin/python" -e "${AGENT_DIR}"
else
    if [[ ! -x "${VENV_DIR}/bin/python" ]]; then
        python3 -m venv "${VENV_DIR}"
    fi
    "${VENV_DIR}/bin/python" -m pip install --upgrade pip
    "${VENV_DIR}/bin/python" -m pip install -e "${AGENT_DIR}"
fi

mkdir -p "${SYSTEMD_USER_DIR}"

cat > "${SERVICE_FILE}" <<EOF
[Unit]
Description=E.K.S.E.N PC Media Agent (MPRIS2 -> E.K.S.E.N Kiosk)
After=graphical-session.target dbus.socket
PartOf=graphical-session.target

[Service]
Type=simple
WorkingDirectory=${AGENT_DIR}
ExecStart=${VENV_DIR}/bin/python -m vision_media_agent.cli run
Restart=always
RestartSec=5
Environment=PYTHONUNBUFFERED=1

[Install]
WantedBy=default.target
EOF

echo "Wrote systemd user service: ${SERVICE_FILE}"

if command -v systemctl >/dev/null 2>&1; then
    systemctl --user daemon-reload
    systemctl --user enable vision-media-agent.service
    if [[ -f "${CONFIG_FILE}" ]]; then
        systemctl --user restart vision-media-agent.service
        echo "Enabled and started vision-media-agent.service."
    else
        echo "Service enabled. Pair first before starting:"
        echo "  ${VENV_DIR}/bin/vision-media-agent pair --pin <6_DIGIT_PIN>"
        echo "Then start with:"
        echo "  systemctl --user start vision-media-agent.service"
    fi
else
    echo "systemctl not found; run manually with:"
    echo "  ${VENV_DIR}/bin/python -m vision_media_agent.cli run"
fi
