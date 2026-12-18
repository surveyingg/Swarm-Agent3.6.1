"""Automatic Safe Sync Script: Copies your latest updated Python agent files & skills/ into the APK project.

Usage examples:
  1) Sync from your local Windows folder (skills + shared modules):
       python sync_python_updates.py --source C:\win_agent
  2) Sync from an Android agent folder (all Android modules + skills):
       python sync_python_updates.py --source C:\my_android_agent
  3) Sync directly from a backup ZIP:
       python sync_python_updates.py --source C:\win_agent\MyLocal_AgentSwarm_v3_CleanBackup.zip
  4) Sync AND push to GitHub to auto-build APK:
       python sync_python_updates.py --source C:\win_agent --git-push
"""

from __future__ import annotations

import argparse
import py_compile
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path
from typing import List

PROJECT_ROOT = Path(__file__).resolve().parent
TARGET_PY_DIR = PROJECT_ROOT / "app" / "src" / "main" / "python"

SHARED_MODULES = {
    "hub_client.py",
    "connectors.py",
    "task_router.py",
    "skill_loader.py",
    "github_researcher.py",
    "evolution_engine.py",
    "workflow_observer.py",
    "jan_ram_guard.py",
}

ANDROID_ONLY_MODULES = {
    "android_tools.py",
    "agent_core.py",
    "llm_router.py",
}

PROTECTED_OR_FORBIDDEN = {
    "apk_runner.py",
    "config.json",
    "tools.py",
    "watchdog.py",
    "main.py",
}

SECRET_PATTERNS = [
    (re.compile(r"AIza[0-9A-Za-z\-_]{30,}"), "Gemini/Google API Key"),
    (re.compile(r"\b\d{8,12}:[A-Za-z0-9_-]{30,}\b"), "Telegram/Bale Bot Token"),
    (re.compile(r"['\"]secret_key['\"]\s*:\s*['\"][0-9a-fA-F]{64}['\"]"), "64-char HMAC secret_key"),
    (re.compile(r"ghp_[0-9A-Za-z]{30,}|github_pat_[0-9A-Za-z_]{30,}"), "GitHub Personal Access Token"),
]


def scan_for_secrets(file_path: Path) -> List[str]:
    text = file_path.read_text(encoding="utf-8", errors="replace")
    hits = []
    for regex, label in SECRET_PATTERNS:
        if regex.search(text):
            hits.append(label)
    return hits


def resolve_source_dir(src: Path, tmp_dir: Path) -> Path:
    if src.is_file() and src.suffix.lower() == ".zip":
        with zipfile.ZipFile(src, "r") as zf:
            zf.extractall(tmp_dir)
        for cand in (
            tmp_dir / "03_android_termux_agent",
            tmp_dir / "android_agent",
            tmp_dir / "win_agent",
            tmp_dir / "02_windows_agent",
            tmp_dir,
        ):
            if (cand / "hub_client.py").is_file() or (cand / "skills").is_dir():
                return cand
        return tmp_dir
    if src.is_dir():
        return src
    raise FileNotFoundError(f"مسیر مبدا یافت نشد: {src}")


def main() -> int:
    if hasattr(sys.stdout, "reconfigure"):
        try:
            sys.stdout.reconfigure(encoding="utf-8", errors="replace")
        except Exception:
            pass

    parser = argparse.ArgumentParser(description="Safe Python Update Sync for Swarm Agent APK")
    parser.add_argument("--source", required=True, help="Path to C:\\win_agent, android_agent folder, or backup .zip")
    parser.add_argument("--skills-only", action="store_true", help="Sync only skills/*.py plugins")
    parser.add_argument("--git-push", action="store_true", help="Commit and push updates to GitHub to trigger APK build")
    parser.add_argument("--commit-msg", default="Sync latest Python agent updates & skills for APK build")
    args = parser.parse_args()

    TARGET_PY_DIR.mkdir(parents=True, exist_ok=True)
    (TARGET_PY_DIR / "skills").mkdir(parents=True, exist_ok=True)

    with tempfile.TemporaryDirectory() as td:
        src_dir = resolve_source_dir(Path(args.source).resolve(), Path(td))
        is_android_source = (src_dir / "android_tools.py").is_file()
        print(f"📂 مبدا شناسایی شد: {src_dir} ({'اندروید' if is_android_source else 'ویندوز / مشترک'})")

        synced: List[Path] = []

        if not args.skills_only:
            allowed = set(SHARED_MODULES)
            if is_android_source:
                allowed |= ANDROID_ONLY_MODULES

            for fname in sorted(allowed):
                if fname in PROTECTED_OR_FORBIDDEN:
                    continue
                candidate = src_dir / fname
                if candidate.is_file():
                    dest = TARGET_PY_DIR / fname
                    shutil.copy2(candidate, dest)
                    synced.append(dest)

        src_skills = src_dir / "skills"
        if src_skills.is_dir():
            for sp in sorted(src_skills.glob("*.py")):
                if sp.name.startswith("_"):
                    continue
                dest = TARGET_PY_DIR / "skills" / sp.name
                shutil.copy2(sp, dest)
                synced.append(dest)

        if not synced:
            print("⚠️ هیچ فایل پایتون مجاز برای همگام‌سازی پیدا نشد.")
            return 1

        print("\n🔍 بررسی صحت کد و امنیت (Zero-Secret Audit):")
        for fp in synced:
            py_compile.compile(str(fp), doraise=True)
            leaks = scan_for_secrets(fp)
            if leaks:
                fp.unlink(missing_ok=True)
                print(f"❌ خطای امنیتی! کلید محرمانه ({', '.join(leaks)}) در {fp.name} پیدا شد و فایل حذف گردید!")
                return 2
            print(f"  ✅ {fp.relative_to(PROJECT_ROOT)}")

        for rogue in PROJECT_ROOT.rglob("config.json"):
            rogue.unlink(missing_ok=True)
            print(f"🛡️ فایل حساس حذف شد تا وارد APK/GitHub نشود: {rogue}")

        print(f"\n🎉 همگام‌سازی {len(synced)} فایل با موفقیت و امنیت کامل انجام شد!")

        if args.git_push:
            print("\n🚀 در حال ارسال تغییرات به GitHub برای بیلد خودکار APK...")
            subprocess.run(["git", "add", "app/src/main/python"], cwd=str(PROJECT_ROOT), check=True)
            diff_chk = subprocess.run(["git", "diff", "--cached", "--quiet"], cwd=str(PROJECT_ROOT))
            if diff_chk.returncode == 0:
                print("ℹ️ تغییری نسبت به آخرین کامیت وجود ندارد.")
            else:
                subprocess.run(["git", "commit", "-m", args.commit_msg], cwd=str(PROJECT_ROOT), check=True)
                subprocess.run(["git", "push"], cwd=str(PROJECT_ROOT), check=True)
                print("✅ تغییرات به GitHub ارسال شد! وارد تب Actions مخزن شوید و APK جدید را دانلود کنید.")

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
