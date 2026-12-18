"""Android/Termux Toolbox + Telegram File Delivery + Termux:API Sensors + Swarm Tools."""

from __future__ import annotations

import datetime
import json
import os
import platform
import shutil
import socket
import subprocess
import sys
import tempfile
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional

import requests

from evolution_engine import EvolutionEngine
from github_researcher import GitHubResearcher
from hub_client import HubClient
from skill_loader import SkillLoader
from workflow_observer import WorkflowObserver


def _truncate(text: str, limit: int = 10000) -> str:
    if len(text) <= limit:
        return text
    half = limit // 2
    return text[:half] + f"\n... [TRUNCATED {len(text) - limit} chars] ...\n" + text[-half:]


def _has_cmd(cmd: str) -> bool:
    return shutil.which(cmd) is not None


def _run_cmd(args: List[str], timeout: int = 15, input_text: Optional[str] = None) -> tuple[int, str, str]:
    proc = subprocess.run(
        args,
        input=input_text,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=timeout,
    )
    return proc.returncode, proc.stdout, proc.stderr


def read_android_battery() -> Dict[str, Any]:
    if not _has_cmd("termux-battery-status"):
        return {"available": False, "note": "بسته termux-api نصب نیست."}
    try:
        rc, out, err = _run_cmd(["termux-battery-status"], timeout=10)
        if rc == 0 and out.strip():
            data = json.loads(out)
            data["available"] = True
            return data
        return {"available": False, "error": (err or out).strip()[:200]}
    except Exception as exc:
        return {"available": False, "error": str(exc)}


def read_android_props() -> Dict[str, str]:
    props: Dict[str, str] = {}
    if not _has_cmd("getprop"):
        return props
    for key, prop_name in (
        ("manufacturer", "ro.product.manufacturer"),
        ("model", "ro.product.model"),
        ("android_version", "ro.build.version.release"),
        ("sdk_int", "ro.build.version.sdk"),
    ):
        try:
            rc, out, _ = _run_cmd(["getprop", prop_name], timeout=5)
            if rc == 0 and out.strip():
                props[key] = out.strip()
        except Exception:
            pass
    return props


class AndroidToolbox:
    def __init__(
        self,
        hub: HubClient,
        base_dir: Path,
        backup_dir: str = "backups",
        workspace_dir: str = "workspace",
        command_timeout_sec: int = 90,
        allow_sensitive_tools: bool = False,
        skill_loader: Optional[SkillLoader] = None,
        github_researcher: Optional[GitHubResearcher] = None,
        evolution_engine: Optional[EvolutionEngine] = None,
        workflow_observer: Optional[WorkflowObserver] = None,
    ) -> None:
        self.hub = hub
        self.base_dir = base_dir
        self.backup_dir = (base_dir / backup_dir).resolve()
        self.workspace_dir = (base_dir / workspace_dir).resolve()
        self.command_timeout_sec = command_timeout_sec
        self.allow_sensitive_tools = bool(allow_sensitive_tools)
        self.current_task_id: int = 0
        self.skill_loader = skill_loader or SkillLoader(base_dir / "skills")
        self.github = github_researcher or GitHubResearcher()
        self.evolution = evolution_engine or EvolutionEngine(base_dir, hub, self.skill_loader, platform_name="android", backup_dir=backup_dir)
        self.observer = workflow_observer or WorkflowObserver(base_dir, hub, workspace_dir=workspace_dir)

        self.backup_dir.mkdir(parents=True, exist_ok=True)
        self.workspace_dir.mkdir(parents=True, exist_ok=True)

        self._http = requests.Session()
        self._extra_descriptions: List[str] = []
        self._http.trust_env = False

        self._tools: Dict[str, Callable[..., Any]] = {
            "run_shell": self.run_shell,
            "run_python": self.run_python,
            "read_file": self.read_file,
            "write_file": self.write_file,
            "list_dir": self.list_dir,
            "send_file_to_telegram": self.send_file_to_telegram,
            "android_device_info": self.android_device_info,
            "android_battery": self.android_battery,
            "android_notify": self.android_notify,
            "android_clipboard_get": self.android_clipboard_get,
            "android_clipboard_set": self.android_clipboard_set,
            "android_vibrate": self.android_vibrate,
            "android_torch": self.android_torch,
            "android_tts": self.android_tts,
            "android_sms_list": self.android_sms_list,
            "android_location": self.android_location,
            "site_health_check": self.site_health_check,
            "list_peers": self.list_peers,
            "get_task_bundle": self.get_task_bundle,
            "blackboard_read": self.blackboard_read,
            "blackboard_write": self.blackboard_write,
            "send_message": self.send_message,
            "create_subtask": self.create_subtask,
            # Phase 8: Dynamic Skills, GitHub Research, Self-Evolution & Playbooks
            "list_skills": self.list_skills,
            "reload_skills": self.reload_skills,
            "run_skill": self.run_skill,
            "github_search_repos": self.github_search_repos,
            "github_get_readme": self.github_get_readme,
            "github_get_file": self.github_get_file,
            "github_latest_release": self.github_latest_release,
            "propose_skill_upgrade": self.propose_skill_upgrade,
            "propose_core_patch": self.propose_core_patch,
            "rollback_last_evolution": self.rollback_last_evolution,
            "playbook_search": self.playbook_search,
            "playbook_save": self.playbook_save,
            "inspect_observation_log": self.inspect_observation_log,
            # v3.2 Full Access: Screen, Gestures, Apps, Install APK, Notifications, SMS & Calls
            "android_screenshot": self.android_screenshot,
            "android_touch_tap": self.android_touch_tap,
            "android_touch_swipe": self.android_touch_swipe,
            "android_accessibility_dump": self.android_accessibility_dump,
            "android_click_text": self.android_click_text,
            "android_type_text": self.android_type_text,
            "android_global_action": self.android_global_action,
            "android_list_apps": self.android_list_apps,
            "android_open_app": self.android_open_app,
            "android_install_apk": self.android_install_apk,
            "android_sms_send": self.android_sms_send,
            "android_sms_received_recent": self.android_sms_received_recent,
            "android_notifications_list": self.android_notifications_list,
            "android_notification_reply": self.android_notification_reply,
            "android_call_phone": self.android_call_phone,
            "android_call_answer": self.android_call_answer,
            "android_call_end": self.android_call_end,
            "android_call_state": self.android_call_state,
            "android_speakerphone": self.android_speakerphone,
            "android_camera_capture": self.android_camera_capture,
            "android_contacts_list": self.android_contacts_list,
            "android_call_log_list": self.android_call_log_list,
            "android_calendar_list": self.android_calendar_list,
            "android_wifi_info": self.android_wifi_info,
            "android_photos_list": self.android_photos_list,
        }

    def add_extra_description(self, block: str) -> None:
        if block and block not in self._extra_descriptions:
            self._extra_descriptions.append(block)

    def tool_descriptions(self) -> str:
        base = """ابزارهای در دسترس روی گوشی اندروید (Termux):
[سیستم، فایل محلی و ارسال فایل واقعی به تلگرام]
1. run_shell: {"command": "دستور bash", "cwd": "اختیاری", "timeout": 90}
2. run_python: {"code": "کد پایتون", "cwd": "اختیاری", "timeout": 90}
3. read_file: {"path": "مسیر", "max_chars": 16000}
4. write_file: {"path": "مسیر", "content": "محتوا"}
5. list_dir: {"path": "مسیر"}
6. send_file_to_telegram: {"path": "مسیر فایل مثل /sdcard/Download/report.pdf یا نام فایل در workspace", "caption": "توضیح اختیاری"} (ارسال خود فایل واقعی به‌صورت ضمیمه در تلگرام — تا ۲۰ مگابایت)

[سخت‌افزار و امکانات گوشی (Termux:API)]
7. android_device_info: {}
8. android_battery: {}
9. android_notify: {"title": "عنوان", "content": "متن", "id": "اختیاری"}
10. android_clipboard_get: {}
11. android_clipboard_set: {"text": "متن"}
12. android_vibrate: {"duration_ms": 400}
13. android_torch: {"state": "on|off"}
14. android_tts: {"text": "متن"}
15. android_sms_list: {"limit": 5}
16. android_location: {"provider": "network|gps"}

[پایش سایت و همکاری چندایجنتی (Swarm)]
17. site_health_check: {"url": "https://..."}
18. list_peers: {}
19. get_task_bundle: {"task_id": 10}
20. blackboard_read: {"project_key": "پروژه", "entry_key": "اختیاری"}
21. blackboard_write: {"project_key": "پروژه", "entry_key": "کلید", "content": "محتوا"}
22. send_message: {"body": "متن", "receiver_uid": "مقصد یا null", "channel": "general"}
23. create_subtask: {"parent_task_id": 1, "title": "عنوان", "instruction": "شرح", "target_platform": "any|windows|android", "requires_consensus": false}

[خودارتقایی، GitHub، حافظه Playbooks و پلاگین‌های پویا (فاز ۸)]
24. list_skills: {} | reload_skills: {} | run_skill: {"name": "skill_...", "args": {...}}
25. github_search_repos: {"query": "موضوع", "language": "python", "limit": 5} | github_get_readme: {"owner_repo": "o/r"}
26. propose_skill_upgrade: {"title": "عنوان", "filename": "my_skill.py", "code": "کد کامل پلاگین (فقط stdlib و requests، دارای SKILL_META و run)", "rationale": "دلیل"}
27. playbook_search: {"query": "کلمه"} | playbook_save: {"slug": "slug", "title": "عنوان", "content": "متن"}
28. inspect_observation_log: {"session_key": "اختیاری", "tail": 30}

[کنترل کامل صفحه، برنامه‌ها (تلگرام/اینستاگرام)، پیامک و تماس — نسخه APK v3.2]
29. android_screenshot: {"path": "/sdcard/Download/screenshot.png"} (اندروید ۱۱+)
30. android_accessibility_dump: {"max_nodes": 140} (خواندن متن‌ها و مختصات تمام المان‌های صفحه فعلی)
31. android_touch_tap: {"x": 500, "y": 500, "duration_ms": 80} | android_touch_swipe: {"x1": 500, "y1": 1500, "x2": 500, "y2": 400, "duration_ms": 350}
32. android_click_text: {"text": "متن دکمه یا آیدی", "exact": false} | android_type_text: {"text": "متن تایپ", "target_hint": "اختیاری"}
33. android_global_action: {"action": "back|home|recents|notifications|quick_settings|screenshot"}
34. android_list_apps: {"query": "اختیاری"} | android_open_app: {"package_or_name": "اینستاگرام|تلگرام|com.instagram.android|...", "uri": "لینک اختیاری"} | android_install_apk: {"path": "مسیر فایل apk"}
35. android_notifications_list: {"limit": 20, "package_filter": "telegram|instagram|..."} | android_notification_reply: {"key": "کلید اعلان", "text": "متن پاسخ"}
36. android_sms_send: {"phone": "09...", "message": "متن پیامک"} | android_sms_list: {"limit": 10} | android_sms_received_recent: {"limit": 10}
38. android_camera_capture: {"path": "مسیر اختیاری", "lens": "back|front"} | android_torch: {"state": "on|off"}
39. android_contacts_list: {"query": "", "limit": 30} | android_call_log_list: {"limit": 20} | android_calendar_list: {"limit": 20}
40. android_wifi_info: {} | android_photos_list: {"limit": 20} | android_location: {"provider": "network|gps"}
37. android_call_phone: {"phone": "09...", "speakerphone": true, "speak_text": "متن اختیاری TTS"} | android_call_answer: {} | android_call_end: {} | android_call_state: {} | android_speakerphone: {"enabled": true}
راهنما: برای کار با اینستاگرام/تلگرام ابتدا با android_open_app برنامه را باز کن، با android_accessibility_dump صفحه را بخوان و با android_click_text / android_type_text / android_touch_tap عمل کن؛ یا پیام‌های دریافتی را با android_notifications_list بخوان و مستقیم با android_notification_reply پاسخ بده.
"""
        extra = ("\n" + "\n\n".join(self._extra_descriptions) + "\n") if self._extra_descriptions else ""
        return base + extra + "\n[پلاگین‌های پویای فعال در skills/]\n" + self.skill_loader.describe_for_prompt() + "\n"

    def execute(self, name: str, args: Dict[str, Any]) -> Dict[str, Any]:
        if not isinstance(args, dict):
            return {"ok": False, "error": "Tool args must be a JSON object."}
        fn = self._tools.get(name)
        if not fn:
            if self.skill_loader.has_skill(name):
                return self.run_skill(name=name, args=args)
            return {"ok": False, "error": f"Unknown tool: {name}"}
        if not isinstance(args, dict):
            return {"ok": False, "error": "Tool args must be a JSON object."}
        try:
            return fn(**args)
        except TypeError as exc:
            return {"ok": False, "error": f"Invalid arguments for {name}: {exc}"}
        except Exception as exc:
            return {"ok": False, "error": f"{type(exc).__name__}: {exc}"}

    def _resolve_path(self, path_str: str) -> Path:
        p = Path(path_str).expanduser()
        if not p.is_absolute():
            p = self.workspace_dir / p
        return p.resolve()

    def _backup_if_exists(self, target: Path) -> Optional[str]:
        if not target.exists() or not target.is_file():
            return None
        stamp = datetime.datetime.now().strftime("%Y%m%d_%H%M%S")
        dest = self.backup_dir / f"{target.name}.{stamp}.bak"
        shutil.copy2(target, dest)
        return str(dest)

    def send_file_to_telegram(
        self,
        path: str,
        caption: str = "",
        task_id: Optional[int] = None,
    ) -> Dict[str, Any]:
        target = self._resolve_path(path)
        if not target.exists():
            return {"ok": False, "error": f"فایل پیدا نشد: {target}"}
        if not target.is_file():
            return {"ok": False, "error": f"مسیر داده‌شده یک فایل نیست: {target}"}

        tid = int(task_id or self.current_task_id or 0)
        if tid <= 0:
            return {"ok": False, "error": "شناسه وظیفه فعال (task_id) برای ضمیمه فایل مشخص نیست."}

        final_caption = caption.strip() or f"📎 {target.name} (از {self.hub.agent_uid})"
        res = self.hub.upload_artifact(task_id=tid, file_path=target, caption=final_caption)
        art = res.get("artifact") or {}
        return {
            "ok": True,
            "artifact_id": art.get("artifact_id"),
            "filename": art.get("filename", target.name),
            "size_bytes": art.get("size_bytes", target.stat().st_size),
            "path": str(target),
            "note": "فایل با موفقیت برای ارسال واقعی در تلگرام آپلود شد.",
        }

    def run_shell(self, command: str, cwd: Optional[str] = None, timeout: Optional[int] = None) -> Dict[str, Any]:
        work_dir = str(self._resolve_path(cwd)) if cwd else str(self.workspace_dir)
        t = int(timeout or self.command_timeout_sec)
        shell_bin = shutil.which("bash") or "/bin/sh"
        try:
            proc = subprocess.run(
                [shell_bin, "-c", command],
                cwd=work_dir,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=t,
            )
            return {"ok": proc.returncode == 0, "returncode": proc.returncode, "stdout": _truncate(proc.stdout), "stderr": _truncate(proc.stderr)}
        except subprocess.TimeoutExpired:
            return {"ok": False, "error": f"Shell command timed out after {t}s"}

    def run_python(self, code: str, cwd: Optional[str] = None, timeout: Optional[int] = None) -> Dict[str, Any]:
        work_dir = str(self._resolve_path(cwd)) if cwd else str(self.workspace_dir)
        t = int(timeout or self.command_timeout_sec)
        tmp_path = None
        try:
            with tempfile.NamedTemporaryFile(mode="w", suffix=".py", encoding="utf-8", delete=False, dir=work_dir) as tmp:
                tmp.write(code)
                tmp_path = tmp.name
            env = os.environ.copy()
            env["PYTHONIOENCODING"] = "utf-8"
            proc = subprocess.run(
                [sys.executable, tmp_path],
                cwd=work_dir,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=t,
                env=env,
            )
            return {"ok": proc.returncode == 0, "returncode": proc.returncode, "stdout": _truncate(proc.stdout), "stderr": _truncate(proc.stderr)}
        except subprocess.TimeoutExpired:
            return {"ok": False, "error": f"Python script timed out after {t}s"}
        finally:
            if tmp_path and os.path.exists(tmp_path):
                try:
                    os.remove(tmp_path)
                except OSError:
                    pass

    def read_file(self, path: str, max_chars: int = 16000) -> Dict[str, Any]:
        target = self._resolve_path(path)
        if not target.exists():
            return {"ok": False, "error": f"File not found: {target}"}
        if not target.is_file():
            return {"ok": False, "error": f"Not a file: {target}"}
        content = target.read_text(encoding="utf-8", errors="replace")
        return {"ok": True, "path": str(target), "size_bytes": target.stat().st_size, "content": _truncate(content, int(max_chars))}

    def write_file(self, path: str, content: str) -> Dict[str, Any]:
        target = self._resolve_path(path)
        target.parent.mkdir(parents=True, exist_ok=True)
        backup_path = self._backup_if_exists(target)
        target.write_text(content, encoding="utf-8")
        return {"ok": True, "path": str(target), "bytes_written": len(content.encode("utf-8")), "backup_created": backup_path}

    def list_dir(self, path: str = ".") -> Dict[str, Any]:
        target = self._resolve_path(path)
        if not target.exists() or not target.is_dir():
            return {"ok": False, "error": f"Directory not found: {target}"}
        entries = [
            {"name": item.name, "type": "dir" if item.is_dir() else "file", "size": item.stat().st_size if item.is_file() else None}
            for item in sorted(target.iterdir(), key=lambda p: (not p.is_dir(), p.name.lower()))[:200]
        ]
        return {"ok": True, "path": str(target), "entries": entries}

    def _read_meminfo_mb(self) -> Dict[str, int]:
        mem: Dict[str, int] = {}
        try:
            with open("/proc/meminfo", "r", encoding="utf-8") as f:
                for line in f:
                    if line.startswith(("MemTotal:", "MemAvailable:")):
                        parts = line.split()
                        if len(parts) >= 2 and parts[1].isdigit():
                            mem[parts[0].rstrip(":")] = int(parts[1]) // 1024
        except Exception:
            pass
        return mem

    def android_device_info(self) -> Dict[str, Any]:
        usage = shutil.disk_usage(self.workspace_dir)
        wifi_info: Dict[str, Any] = {}
        if _has_cmd("termux-wifi-connectioninfo"):
            try:
                rc, out, _ = _run_cmd(["termux-wifi-connectioninfo"], timeout=8)
                if rc == 0 and out.strip():
                    wifi_info = json.loads(out)
            except Exception:
                pass
        return {
            "ok": True,
            "hostname": socket.gethostname(),
            "platform": platform.platform(),
            "python": platform.python_version(),
            "android_props": read_android_props(),
            "battery": read_android_battery(),
            "memory_mb": self._read_meminfo_mb(),
            "storage_free_gb": round(usage.free / (1024 ** 3), 2),
            "workspace_dir": str(self.workspace_dir),
            "termux_api_installed": _has_cmd("termux-battery-status"),
            "wifi": wifi_info,
        }

    def android_battery(self) -> Dict[str, Any]:
        bat = read_android_battery()
        return {"ok": bool(bat.get("available")), "battery": bat}

    def android_notify(self, title: str, content: str, id: str = "agent_notify") -> Dict[str, Any]:
        if not _has_cmd("termux-notification"):
            return {"ok": False, "error": "termux-notification در دسترس نیست."}
        rc, out, err = _run_cmd(["termux-notification", "--id", str(id), "--title", str(title), "--content", str(content)], timeout=10)
        return {"ok": rc == 0, "stdout": out.strip(), "stderr": err.strip()}

    def android_clipboard_get(self) -> Dict[str, Any]:
        if not _has_cmd("termux-clipboard-get"):
            return {"ok": False, "error": "termux-clipboard-get در دسترس نیست."}
        rc, out, err = _run_cmd(["termux-clipboard-get"], timeout=10)
        return {"ok": rc == 0, "text": _truncate(out, 4000), "stderr": err.strip()}

    def android_clipboard_set(self, text: str) -> Dict[str, Any]:
        if not _has_cmd("termux-clipboard-set"):
            return {"ok": False, "error": "termux-clipboard-set در دسترس نیست."}
        rc, out, err = _run_cmd(["termux-clipboard-set"], timeout=10, input_text=str(text))
        return {"ok": rc == 0, "stdout": out.strip(), "stderr": err.strip()}

    def android_vibrate(self, duration_ms: int = 400) -> Dict[str, Any]:
        if not _has_cmd("termux-vibrate"):
            return {"ok": False, "error": "termux-vibrate در دسترس نیست."}
        ms = max(50, min(3000, int(duration_ms)))
        rc, out, err = _run_cmd(["termux-vibrate", "-d", str(ms)], timeout=10)
        return {"ok": rc == 0, "duration_ms": ms, "stderr": err.strip()}

    def android_torch(self, state: str = "off") -> Dict[str, Any]:
        if not _has_cmd("termux-torch"):
            return {"ok": False, "error": "termux-torch در دسترس نیست."}
        st = "on" if str(state).strip().lower() == "on" else "off"
        rc, out, err = _run_cmd(["termux-torch", st], timeout=10)
        return {"ok": rc == 0, "state": st, "stderr": err.strip()}

    def android_tts(self, text: str) -> Dict[str, Any]:
        if not _has_cmd("termux-tts-speak"):
            return {"ok": False, "error": "termux-tts-speak در دسترس نیست."}
        rc, out, err = _run_cmd(["termux-tts-speak", str(text)[:400]], timeout=20)
        return {"ok": rc == 0, "stderr": err.strip()}

    def android_sms_list(self, limit: int = 5) -> Dict[str, Any]:
        if not self.allow_sensitive_tools:
            return {"ok": False, "error": "دسترسی به پیامک‌ها غیرفعال است (allow_sensitive_tools=false)."}
        if not _has_cmd("termux-sms-list"):
            return {"ok": False, "error": "termux-sms-list در دسترس نیست."}
        rc, out, err = _run_cmd(["termux-sms-list", "-l", str(max(1, min(20, int(limit))))], timeout=15)
        if rc != 0:
            return {"ok": False, "error": (err or out).strip()}
        try:
            return {"ok": True, "messages": json.loads(out)}
        except json.JSONDecodeError:
            return {"ok": True, "raw": _truncate(out, 4000)}

    def android_location(self, provider: str = "network") -> Dict[str, Any]:
        if not self.allow_sensitive_tools:
            return {"ok": False, "error": "دسترسی به موقعیت مکانی غیرفعال است (allow_sensitive_tools=false)."}
        if not _has_cmd("termux-location"):
            return {"ok": False, "error": "termux-location در دسترس نیست."}
        prov = provider if provider in ("gps", "network", "passive") else "network"
        rc, out, err = _run_cmd(["termux-location", "-p", prov], timeout=25)
        if rc != 0:
            return {"ok": False, "error": (err or out).strip()}
        try:
            return {"ok": True, "location": json.loads(out)}
        except json.JSONDecodeError:
            return {"ok": True, "raw": out.strip()}

    def site_health_check(self, url: str, timeout: int = 15) -> Dict[str, Any]:
        try:
            resp = self._http.get(url, timeout=int(timeout), allow_redirects=True)
            body = resp.text[:4000]
            markers = ("Parse error:", "Fatal error:", "Uncaught Error:", "Uncaught Exception:", "HTTP ERROR 500")
            detected = [m for m in markers if m.lower() in body.lower()]
            healthy = (200 <= resp.status_code < 400) and not detected
            return {"ok": healthy, "url": url, "status_code": resp.status_code, "detected_php_errors": detected, "snippet": _truncate(body, 500)}
        except Exception as exc:
            return {"ok": False, "url": url, "error": f"{type(exc).__name__}: {exc}"}

    def list_peers(self) -> Dict[str, Any]:
        return {"ok": True, "peers": self.hub.list_peers()}

    def get_task_bundle(self, task_id: int) -> Dict[str, Any]:
        return self.hub.get_task_bundle(int(task_id))

    def blackboard_read(self, project_key: str, entry_key: str = "") -> Dict[str, Any]:
        return self.hub.blackboard_read(project_key=project_key, entry_key=entry_key)

    def blackboard_write(self, project_key: str, entry_key: str, content: str) -> Dict[str, Any]:
        return self.hub.blackboard_write(project_key=project_key, entry_key=entry_key, content=content)

    def send_message(self, body: str, receiver_uid: Optional[str] = None, channel: str = "general") -> Dict[str, Any]:
        return self.hub.send_message(body=body, receiver_uid=receiver_uid, channel=channel)

    def create_subtask(
        self,
        parent_task_id: int,
        title: str,
        instruction: str,
        target_platform: str = "any",
        preferred_agent_uid: Optional[str] = None,
        priority: int = 7,
        requires_consensus: bool = False,
        min_votes: int = 1,
        project_key: str = "",
        depends_on: Optional[List[int]] = None,
    ) -> Dict[str, Any]:
        payload_data: Dict[str, Any] = {}
        if project_key:
            payload_data["project_key"] = project_key
        if depends_on:
            payload_data["depends_on"] = [int(x) for x in depends_on if str(x).isdigit()]
        return self.hub.create_subtask(
            parent_task_id=int(parent_task_id),
            title=title,
            instruction=instruction,
            target_platform=target_platform,
            preferred_agent_uid=preferred_agent_uid,
            priority=int(priority),
            requires_consensus=bool(requires_consensus),
            min_votes=int(min_votes),
            payload_data=payload_data or None,
        )

    # ------------------------------------------------------------------
    # Phase 8: Dynamic Skills, GitHub Research, Self-Evolution & Playbooks
    # ------------------------------------------------------------------
    def list_skills(self) -> Dict[str, Any]:
        return {"ok": True, "skills": self.skill_loader.list_skills()}

    def reload_skills(self) -> Dict[str, Any]:
        return self.skill_loader.reload_skills()

    def run_skill(self, name: str, args: Optional[Dict[str, Any]] = None) -> Dict[str, Any]:
        ctx = {
            "agent_uid": self.hub.agent_uid,
            "base_dir": str(self.base_dir),
            "workspace_dir": str(self.workspace_dir),
            "task_id": self.current_task_id,
        }
        return self.skill_loader.execute(name, args or {}, context=ctx)

    def github_search_repos(self, query: str, language: str = "", limit: int = 5) -> Dict[str, Any]:
        return self.github.search_repos(query=query, language=language, limit=limit)

    def github_get_readme(self, owner_repo: str, max_chars: int = 7000) -> Dict[str, Any]:
        return self.github.get_readme(owner_repo=owner_repo, max_chars=max_chars)

    def github_get_file(self, owner_repo: str, path: str, ref: str = "", max_chars: int = 8000) -> Dict[str, Any]:
        return self.github.get_file(owner_repo=owner_repo, path=path, ref=ref, max_chars=max_chars)

    def github_latest_release(self, owner_repo: str) -> Dict[str, Any]:
        return self.github.latest_release(owner_repo=owner_repo)

    def propose_skill_upgrade(
        self,
        title: str,
        filename: str = "",
        code: str = "",
        rationale: str = "",
        github_url: str = "",
        proposal_type: str = "skill_plugin",
        target_platform: str = "any",
        target_file: str = "",
        new_code: str = "",
    ) -> Dict[str, Any]:
        eff_file = (filename or target_file or "custom_skill.py").strip()
        eff_code = code if code else new_code
        if not eff_code or not eff_code.strip():
            return {"ok": False, "error": "کد پلاگین (code) خالی است."}
        return self.evolution.propose_upgrade(
            title=title,
            target_file=eff_file,
            new_code=eff_code,
            rationale=rationale,
            proposal_type=proposal_type,
            github_url=github_url,
            target_platform=target_platform,
        )

    def propose_core_patch(
        self,
        title: str,
        target_file: str,
        code: str,
        rationale: str = "",
    ) -> Dict[str, Any]:
        return self.evolution.propose_upgrade(
            title=title,
            target_file=target_file,
            new_code=code,
            rationale=rationale,
            proposal_type="core_patch",
            target_platform=self.evolution.platform_name,
        )

    def rollback_last_evolution(self, reason: str = "Requested by agent/user") -> Dict[str, Any]:
        return self.evolution.rollback_last_evolution(reason=reason)

    def playbook_search(self, query: str = "", category: str = "", limit: int = 8) -> Dict[str, Any]:
        return {"ok": True, "playbooks": self.hub.playbook_search(query=query, category=category, limit=limit)}

    def playbook_save(
        self,
        title: str,
        content: str,
        slug: str = "",
        category: str = "workflow",
        trigger_hint: str = "",
        confidence: int = 85,
    ) -> Dict[str, Any]:
        return self.hub.playbook_upsert(
            slug=slug,
            title=title,
            content=content,
            category=category,
            trigger_hint=trigger_hint,
            confidence=confidence,
        )

    def inspect_observation_log(self, session_key: str = "", tail: int = 40) -> Dict[str, Any]:
        return self.observer.inspect_log(session_key=session_key, tail=tail)

    # ------------------------------------------------------------------
    # v3.2 Full-Access Methods (Termux fallbacks; overridden natively inside APK)
    # ------------------------------------------------------------------
    def android_screenshot(self, path: str = "/sdcard/Download/screenshot.png") -> Dict[str, Any]:
        if not _has_cmd("screencap"):
            return {"ok": False, "error": "در حالت خارج از APK، دستور screencap در دسترس نیست."}
        rc, out, err = _run_cmd(["screencap", "-p", path], timeout=15)
        return {"ok": rc == 0, "path": path} if rc == 0 else {"ok": False, "error": (err or out).strip()}

    def android_touch_tap(self, x: int = 500, y: int = 500, duration_ms: int = 80) -> Dict[str, Any]:
        if not _has_cmd("input"):
            return {"ok": False, "error": "دستور input در این محیط نیاز به APK یا دسترسی روت/ADB دارد."}
        rc, out, err = _run_cmd(["input", "tap", str(int(x)), str(int(y))], timeout=10)
        return {"ok": rc == 0, "x": int(x), "y": int(y)} if rc == 0 else {"ok": False, "error": (err or out).strip()}

    def android_touch_swipe(self, x1: int = 500, y1: int = 1500, x2: int = 500, y2: int = 400, duration_ms: int = 350) -> Dict[str, Any]:
        if not _has_cmd("input"):
            return {"ok": False, "error": "دستور input در این محیط در دسترس نیست."}
        rc, out, err = _run_cmd(["input", "swipe", str(int(x1)), str(int(y1)), str(int(x2)), str(int(y2)), str(int(duration_ms))], timeout=10)
        return {"ok": rc == 0} if rc == 0 else {"ok": False, "error": (err or out).strip()}

    def android_accessibility_dump(self, max_nodes: int = 140) -> Dict[str, Any]:
        if not _has_cmd("uiautomator"):
            return {"ok": False, "error": "uiautomator فقط در APK (AccessibilityService) یا ADB در دسترس است."}
        rc, out, err = _run_cmd(["uiautomator", "dump"], timeout=15)
        dump_path = Path("/sdcard/window_dump.xml")
        if rc == 0 and dump_path.exists():
            return {"ok": True, "content": _truncate(dump_path.read_text(encoding="utf-8", errors="replace"), 15000)}
        return {"ok": False, "error": (err or out).strip()}

    def android_click_text(self, text: str, exact: bool = False) -> Dict[str, Any]:
        return {"ok": False, "error": "این ابزار فقط در نسخه APK با سرویس دسترسی‌پذیری فعال است."}

    def android_type_text(self, text: str, target_hint: str = "") -> Dict[str, Any]:
        return {"ok": False, "error": "این ابزار فقط در نسخه APK با سرویس دسترسی‌پذیری فعال است."}

    def android_global_action(self, action: str = "back") -> Dict[str, Any]:
        return {"ok": False, "error": "این ابزار فقط در نسخه APK با سرویس دسترسی‌پذیری فعال است."}

    def android_list_apps(self, query: str = "") -> Dict[str, Any]:
        return {"ok": False, "error": "این ابزار فقط در نسخه APK در دسترس است."}

    def android_open_app(self, package_or_name: str, uri: str = "") -> Dict[str, Any]:
        return {"ok": False, "error": "این ابزار فقط در نسخه APK در دسترس است."}

    def android_install_apk(self, path: str) -> Dict[str, Any]:
        return {"ok": False, "error": "این ابزار فقط در نسخه APK در دسترس است."}

    def android_sms_send(self, phone: str, message: str) -> Dict[str, Any]:
        if _has_cmd("termux-sms-send"):
            rc, out, err = _run_cmd(["termux-sms-send", "-n", phone, message], timeout=15)
            return {"ok": rc == 0, "to": phone} if rc == 0 else {"ok": False, "error": (err or out).strip()}
        return {"ok": False, "error": "ارسال پیامک نیاز به APK یا termux-api دارد."}

    def android_sms_received_recent(self, limit: int = 10) -> Dict[str, Any]:
        return self.android_sms_list(limit=limit)

    def android_notifications_list(self, limit: int = 20, package_filter: str = "") -> Dict[str, Any]:
        return {"ok": False, "error": "خواندن اعلان‌ها نیاز به APK با مجوز Notification Listener دارد."}

    def android_notification_reply(self, key: str, text: str) -> Dict[str, Any]:
        return {"ok": False, "error": "پاسخ مستقیم به اعلان نیاز به APK با مجوز Notification Listener دارد."}

    def android_call_phone(self, phone: str, speakerphone: bool = True, speak_text: str = "") -> Dict[str, Any]:
        return {"ok": False, "error": "تماس تلفنی مستقیم نیاز به APK دارد."}

    def android_call_answer(self) -> Dict[str, Any]:
        return {"ok": False, "error": "پاسخ به تماس نیاز به APK (اندروید ۸+) دارد."}

    def android_call_end(self) -> Dict[str, Any]:
        return {"ok": False, "error": "قطع تماس نیاز به APK (اندروید ۹+) دارد."}

    def android_call_state(self) -> Dict[str, Any]:
        return {"ok": False, "error": "وضعیت تماس نیاز به APK دارد."}

    def android_speakerphone(self, enabled: bool = True) -> Dict[str, Any]:
        return {"ok": False, "error": "کنترل اسپیکرفون نیاز به APK دارد."}

    def android_camera_capture(self, path: str = "", lens: str = "back") -> Dict[str, Any]:
        return {"ok": False, "error": "گرفتن عکس با دوربین نیاز به نسخه APK v3.4 دارد."}

    def android_contacts_list(self, query: str = "", limit: int = 30) -> Dict[str, Any]:
        return {"ok": False, "error": "خواندن مخاطبین نیاز به نسخه APK v3.4 دارد."}

    def android_call_log_list(self, limit: int = 20) -> Dict[str, Any]:
        return {"ok": False, "error": "خواندن تاریخچه تماس نیاز به نسخه APK v3.4 دارد."}

    def android_calendar_list(self, limit: int = 20) -> Dict[str, Any]:
        return {"ok": False, "error": "خواندن تقویم نیاز به نسخه APK v3.4 دارد."}

    def android_wifi_info(self) -> Dict[str, Any]:
        return {"ok": False, "error": "اطلاعات وای‌فای نیاز به نسخه APK v3.4 دارد."}

    def android_photos_list(self, limit: int = 20) -> Dict[str, Any]:
        return {"ok": False, "error": "فهرست تصاویر نیاز به نسخه APK v3.4 دارد."}
