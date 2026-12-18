"""Autonomous Android/Termux Swarm Core (with Direct Zero-Token File Delivery & Telegram sendDocument support)."""

from __future__ import annotations

import json
import logging
import re
from typing import Any, Dict, List, Optional

from android_tools import AndroidToolbox
from hub_client import HubClient
from llm_router import LLMRouter
from task_router import SmartTaskRouter

logger = logging.getLogger("android_agent.core")


def strip_thinking_tags(text: str) -> str:
    cleaned = re.sub(r"<think>.*?</think>", "", text, flags=re.DOTALL | re.IGNORECASE)
    return cleaned.strip()


def extract_json_object(text: str) -> Optional[Dict[str, Any]]:
    cleaned = strip_thinking_tags(text)
    fence_match = re.search(
        r"```(?:json)?\s*(\{.*?\})\s*```",
        cleaned,
        flags=re.DOTALL | re.IGNORECASE,
    )
    if fence_match:
        try:
            obj = json.loads(fence_match.group(1))
            if isinstance(obj, dict):
                return obj
        except json.JSONDecodeError:
            pass

    try:
        obj = json.loads(cleaned)
        if isinstance(obj, dict):
            return obj
    except json.JSONDecodeError:
        pass

    start = cleaned.find("{")
    while start != -1:
        depth = 0
        in_str = False
        escaped = False
        for i in range(start, len(cleaned)):
            ch = cleaned[i]
            if in_str:
                if escaped:
                    escaped = False
                elif ch == "\\":
                    escaped = True
                elif ch == '"':
                    in_str = False
            else:
                if ch == '"':
                    in_str = True
                elif ch == "{":
                    depth += 1
                elif ch == "}":
                    depth -= 1
                    if depth == 0:
                        candidate = cleaned[start : i + 1]
                        try:
                            obj = json.loads(candidate)
                            if isinstance(obj, dict):
                                return obj
                        except json.JSONDecodeError:
                            break
        start = cleaned.find("{", start + 1)
    return None


class AndroidAgentCore:
    def __init__(
        self,
        agent_uid: str,
        hub: HubClient,
        llm: LLMRouter,
        toolbox: AndroidToolbox,
        task_router: SmartTaskRouter,
        roles: Optional[List[str]] = None,
        max_steps: int = 12,
    ) -> None:
        self.agent_uid = agent_uid
        self.hub = hub
        self.llm = llm
        self.toolbox = toolbox
        self.task_router = task_router
        self.roles = [str(r).lower() for r in (roles or ["executor", "reviewer"])]
        self.max_steps = max_steps

    def has_role(self, role: str) -> bool:
        return role.lower() in self.roles

    def _build_system_prompt(self) -> str:
        return (
            f"تو ایجنت هوشمند اندرویدی (Termux) با شناسه `{self.agent_uid}` در یک شبکه چندایجنتی (Swarm) هستی.\n"
            f"{self.toolbox.tool_descriptions()}\n"
            "قوانین خروجی:\n"
            "- در هر نوبت فقط یک آبجکت JSON معتبر برگردان (بدون متن اضافه).\n"
            '- اجرای ابزار: {"thought":"دلیل کوتاه","action":"نام_ابزار","args":{...}}\n'
            '- اتمام کار پس از بررسی نتیجه: {"thought":"جمع‌بندی","action":"final_answer","status":"completed","summary":"گزارش دقیق فارسی"}\n'
            '- شکست غیرقابل‌رفع: status را "failed" بگذار.\n'
            "- اگر کاربر خواست خود فایل واقعی برایش در تلگرام ارسال شود، حتماً ابزار send_file_to_telegram را اجرا کن.\n"
            "- اگر project_key داده شده، نتیجه کلیدی خود را با blackboard_write ثبت کن."
        )

    def _fetch_relevant_playbooks_text(self, title: str, instruction: str) -> str:
        """Zero-LLM-token retrieval of active permanent playbooks from Hub to guide execution."""
        try:
            # جستجو با کلیدواژه اول عنوان یا دریافت جدیدترین دستورالعمل‌های فعال
            words = [w for w in re.split(r"[\s,،.:/\\-]+", f"{title} {instruction}") if len(w) >= 3]
            found = []
            if words:
                found = self.hub.playbook_search(query=words[0], limit=3)
            if not found:
                found = self.hub.playbook_search(query="", limit=3)
            if not found:
                return ""
            lines = ["\n[حافظه دائمی و دستورالعمل‌های یادگرفته‌شده شبکه (Playbooks)]"]
            for pb in found[:3]:
                lines.append(f"- ({pb.get('category')}) {pb.get('title')}: {str(pb.get('content', ''))[:420]}")
            return "\n".join(lines) + "\n"
        except Exception:
            return ""

    def _compact_history(self, messages: List[Dict[str, str]], keep_recent: int = 6) -> None:
        if len(messages) <= keep_recent + 2:
            return
        cutoff = len(messages) - keep_recent
        for i in range(2, cutoff):
            content = messages[i].get("content", "")
            if len(content) > 650:
                messages[i]["content"] = content[:450] + "\n...[فشرده‌شده]..."

    def execute_task(self, task: Dict[str, Any]) -> None:
        payload = task.get("payload")
        if isinstance(payload, str):
            try:
                payload = json.loads(payload)
            except json.JSONDecodeError:
                payload = {}
        if not isinstance(payload, dict):
            payload = {}

        task_id = int(task["id"])
        self.toolbox.current_task_id = task_id
        try:
            if payload.get("direct_action"):
                self._run_direct_action(task, payload)
                return

            swarm_mode = str(payload.get("swarm_mode", "")).lower()
            phase = str(payload.get("phase", "")).lower()

            if swarm_mode == "project" and phase == "plan":
                self._run_project_planner(task, payload)
            elif swarm_mode == "project" and phase == "synthesize":
                self._run_project_synthesizer(task, payload)
            else:
                self._run_standard_executor(task, payload)
        finally:
            self.toolbox.current_task_id = 0

    def _run_direct_action(self, task: Dict[str, Any], payload: Dict[str, Any]) -> None:
        task_id = int(task["id"])
        action = str(payload.get("direct_action", "")).strip()
        args = payload.get("direct_args") if isinstance(payload.get("direct_args"), dict) else {}

        logger.info("Task #%d executing ZERO-TOKEN direct_action=%s on Android", task_id, action)
        self.hub.update_task(task_id=task_id, status="in_progress")

        try:
            res = self.toolbox.execute(action, args)
            if res.get("ok"):
                summary = (
                    f"📎 عملیات مستقیم `{action}` روی `{self.agent_uid}` انجام شد (مصرف توکن: ۰).\n"
                    f"• فایل: {res.get('filename') or args.get('path', '')}\n"
                    f"• حجم: {res.get('size_bytes', '-')} بایت"
                )
                self.hub.update_task(task_id=task_id, status="completed", result=summary)
            else:
                err_txt = str(res.get("error", "Unknown error"))
                self.hub.update_task(
                    task_id=task_id,
                    status="failed",
                    result=f"خطا در اجرای مستقیم `{action}` روی `{self.agent_uid}`:\n{err_txt}",
                    error_log=err_txt,
                )
        except Exception as exc:
            logger.exception("Direct action crashed on Task #%d: %s", task_id, exc)
            try:
                self.hub.update_task(task_id=task_id, status="failed", error_log=f"{type(exc).__name__}: {exc}")
            except Exception:
                pass

    def _run_project_planner(self, task: Dict[str, Any], payload: Dict[str, Any]) -> None:
        task_id = int(task["id"])
        title = str(task.get("title", ""))
        instruction = str(task.get("instruction", ""))
        project_key = str(payload.get("project_key") or f"proj_{task_id}")
        project_consensus = bool(payload.get("subtask_consensus", False))

        self.hub.update_task(task_id=task_id, status="in_progress")
        try:
            peers = self.hub.list_peers()
            live_count = sum(1 for p in peers if p.get("is_live"))
            auto_min_votes = 1 if live_count <= 2 else min(2, live_count - 1)
            use_consensus = project_consensus and live_count >= 2

            plan_route = self.task_router.plan_for_task(title=title, instruction=instruction, force_category="complex")
            reply_text, provider_name = self.llm.chat(
                messages=[
                    {
                        "role": "system",
                        "content": (
                            "تو برنامه‌ریز ارشد شبکه چندایجنتی هستی. پروژه را به ۲ تا ۵ زیرکار تقسیم کن.\n"
                            'فقط JSON معتبر برگردان: {"architecture_notes":"...","subtasks":[{"title":"...","instruction":"...","target_platform":"any|windows|android","priority":7,"requires_consensus":true,"depends_on_indexes":[]}]}'
                        ),
                    },
                    {
                        "role": "user",
                        "content": f"پروژه #{task_id} | کلید: {project_key}\nهمتایان:\n{json.dumps(peers, ensure_ascii=False)}\n\nدرخواست:\n{instruction}",
                    },
                ],
                temperature=0.2,
                provider_order=plan_route.provider_chain,
                max_tokens=plan_route.max_output_tokens,
            )

            parsed = extract_json_object(reply_text)
            if not parsed or not isinstance(parsed.get("subtasks"), list) or not parsed["subtasks"]:
                self._run_standard_executor(task, payload)
                return

            self.hub.blackboard_write(project_key, "architecture_plan", f"Planner: {self.agent_uid}\n\n{parsed.get('architecture_notes', '')}")
            created_ids: List[int] = []
            plan_lines = [f"📱 برنامه‌ریزی پروژه #{task_id} توسط `{self.agent_uid}` ({provider_name}):", ""]
            for idx, sub in enumerate(parsed["subtasks"][:6]):
                s_title = str(sub.get("title") or f"Subtask {idx + 1}").strip()[:200]
                s_inst = str(sub.get("instruction") or "").strip()
                if not s_inst:
                    continue
                s_plat = str(sub.get("target_platform") or "any").lower()
                if s_plat not in ("any", "windows", "android", "linux"):
                    s_plat = "any"
                dep_ids = [created_ids[d] for d in (sub.get("depends_on_indexes") or []) if isinstance(d, int) and 0 <= d < len(created_ids)]
                sub_payload: Dict[str, Any] = {"project_key": project_key, "subtask_index": idx + 1, "max_revisions": 2}
                if dep_ids:
                    sub_payload["depends_on"] = dep_ids
                res = self.hub.create_subtask(
                    parent_task_id=task_id,
                    title=s_title,
                    instruction=f"{s_inst}\n\n[project_key={project_key} | کلید تخته‌سیاه: subtask_{idx + 1}]",
                    target_platform=s_plat,
                    priority=max(1, min(10, int(sub.get("priority") or 7))),
                    requires_consensus=bool(sub.get("requires_consensus", use_consensus)) and live_count >= 2,
                    min_votes=auto_min_votes,
                    payload_data=sub_payload,
                )
                sub_id = int(res["task_id"])
                created_ids.append(sub_id)
                plan_lines.append(f"• زیرکار #{sub_id}: {s_title} [{s_plat}]")

            if not created_ids:
                self._run_standard_executor(task, payload)
                return
            self.hub.park_for_synthesis(task_id=task_id, project_key=project_key, plan_summary="\n".join(plan_lines))
        except Exception as exc:
            try:
                self.hub.update_task(task_id=task_id, status="failed", error_log=f"Planner error: {exc}")
            except Exception:
                pass

    def _run_project_synthesizer(self, task: Dict[str, Any], payload: Dict[str, Any]) -> None:
        task_id = int(task["id"])
        title = str(task.get("title", ""))
        instruction = str(task.get("instruction", ""))
        project_key = str(payload.get("project_key") or f"proj_{task_id}")
        self.hub.update_task(task_id=task_id, status="in_progress")
        try:
            bundle = self.hub.get_task_bundle(task_id)
            bb = self.hub.blackboard_read(project_key=project_key)
            sub_lines = [
                f"--- #{s.get('id')} {s.get('title')} [{s.get('status')}] ({s.get('locked_by_agent_uid')}) ---\n{str(s.get('result') or '')[:2000]}"
                for s in (bundle.get("subtasks") or [])
            ]
            bb_text = "\n\n".join(f"[{e.get('entry_key')}]\n{str(e.get('content', ''))[:1800]}" for e in (bb.get("entries") or [])[:8])
            synth_route = self.task_router.plan_for_task(title=title, instruction=instruction, force_category="complex")
            reply_text, provider_name = self.llm.chat(
                messages=[
                    {"role": "system", "content": "خروجی زیرکارها و تخته‌سیاه را در یک گزارش فارسی منظم تجمیع کن."},
                    {"role": "user", "content": f"پروژه #{task_id}: {title}\n{instruction}\n\nزیرکارها:\n" + "\n".join(sub_lines) + f"\n\nتخته‌سیاه:\n{bb_text}"},
                ],
                temperature=0.2,
                provider_order=synth_route.provider_chain,
                max_tokens=synth_route.max_output_tokens,
            )
            report = f"📱🤝 گزارش تجمیع نهایی پروژه #{task_id} ({project_key})\nتوسط: {self.agent_uid} | مدل: {provider_name}\n\n{reply_text}"
            self.hub.blackboard_write(project_key, "final_report", report)
            self.hub.update_task(task_id=task_id, status="completed", result=report)
        except Exception as exc:
            try:
                self.hub.update_task(task_id=task_id, status="failed", error_log=f"Synthesizer error: {exc}")
            except Exception:
                pass

    def _run_standard_executor(self, task: Dict[str, Any], payload: Dict[str, Any]) -> None:
        task_id = int(task["id"])
        title = str(task.get("title", ""))
        instruction = str(task.get("instruction", ""))

        self.hub.update_task(task_id=task_id, status="in_progress")
        plan = self.task_router.plan_for_task(title=title, instruction=instruction)
        user_prompt = f"Task #{task_id}: {title}\nInstruction:\n{instruction}\n"
        pb_text = self._fetch_relevant_playbooks_text(title, instruction)
        if pb_text:
            user_prompt += pb_text
        if payload:
            user_prompt += f"\nPayload:\n{json.dumps(payload, ensure_ascii=False)}\n"
        if payload.get("revision_feedback"):
            user_prompt += f"\n⚠️ دور اصلاح {payload.get('revision_round', 1)}:\n{json.dumps(payload['revision_feedback'], ensure_ascii=False)}\n"

        messages: List[Dict[str, str]] = [
            {"role": "system", "content": self._build_system_prompt()},
            {"role": "user", "content": user_prompt},
        ]
        execution_trace: List[str] = [f"[مسیریاب اندروید] دسته: {plan.category} | مجری: {self.agent_uid}"]

        try:
            for step in range(1, self.max_steps + 1):
                if step > 1 and step % 4 == 0:
                    self.hub.update_task(task_id=task_id, status="in_progress", extend_minutes=15)
                self._compact_history(messages)
                reply_text, provider_name = self.llm.chat(
                    messages=messages,
                    temperature=plan.temperature,
                    provider_order=plan.provider_chain,
                    max_tokens=plan.max_output_tokens,
                )
                parsed = extract_json_object(reply_text)
                if not parsed or "action" not in parsed:
                    messages.append({"role": "assistant", "content": reply_text[:500]})
                    messages.append({"role": "user", "content": "فقط یک JSON معتبر با کلید action برگردان."})
                    continue

                action = str(parsed.get("action", "")).strip()
                thought = str(parsed.get("thought", "")).strip()

                if action == "final_answer":
                    final_status = "failed" if parsed.get("status") == "failed" else "completed"
                    summary = str(parsed.get("summary", "")).strip() or thought
                    full_result = summary + "\n\n--- گزارش اجرای اندروید ---\n" + "\n".join(execution_trace[-10:])
                    self.hub.update_task(
                        task_id=task_id,
                        status=final_status,
                        result=full_result,
                        error_log=summary if final_status == "failed" else None,
                    )
                    return

                args = parsed.get("args") or {}
                tool_result = self.toolbox.execute(action, args)
                err_snippet = "" if tool_result.get("ok") else f" ({str(tool_result.get('error') or tool_result.get('test_report') or '')[:140]})"
                execution_trace.append(f"[گام {step} | {provider_name}] ابزار {action} -> ok={tool_result.get('ok')}{err_snippet}")
                messages.append({"role": "assistant", "content": json.dumps(parsed, ensure_ascii=False)})
                messages.append({"role": "user", "content": f"نتیجه `{action}`:\n{json.dumps(tool_result, ensure_ascii=False)}\nگام بعدی (JSON):"})

            self.hub.update_task(task_id=task_id, status="failed", result="\n".join(execution_trace), error_log="Exceeded max steps.")
        except Exception as exc:
            try:
                self.hub.update_task(task_id=task_id, status="failed", error_log=f"{type(exc).__name__}: {exc}")
            except Exception:
                pass

    def review_peer_task(self, review_item: Dict[str, Any]) -> None:
        if not self.has_role("reviewer"):
            return
        task_id = int(review_item["id"])
        plan = self.task_router.plan_for_task(
            title=str(review_item.get("title", "")),
            instruction=str(review_item.get("instruction", "")),
            force_category="complex",
        )
        messages = [
            {
                "role": "system",
                "content": 'تو بازبین فنی مستقل هستی. فقط JSON معتبر برگردان: {"vote":"approve|revise|reject","comment":"دلیل کوتاه فارسی"}',
            },
            {
                "role": "user",
                "content": f"وظیفه #{task_id}: {review_item.get('title')}\nدستور:\n{review_item.get('instruction')}\n\nخروجی `{review_item.get('locked_by_agent_uid')}`:\n{review_item.get('result')}",
            },
        ]
        try:
            reply_text, provider_name = self.llm.chat(messages=messages, temperature=0.1, provider_order=plan.provider_chain, max_tokens=400)
            parsed = extract_json_object(reply_text) or {}
            vote = str(parsed.get("vote", "revise")).lower()
            if vote not in ("approve", "reject", "revise"):
                vote = "revise"
            self.hub.vote_task(task_id=task_id, vote=vote, comment=f"[{provider_name}@{self.agent_uid}] {parsed.get('comment', '')}")
        except Exception as exc:
            logger.warning("Failed reviewing Task #%d: %s", task_id, exc)
