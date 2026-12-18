"""Smart Task Classifier & Lowest-Token Model Dispatcher (Android/Termux Edition)."""

from __future__ import annotations

import json
import logging
import re
from dataclasses import dataclass
from typing import Any, Dict, List

from llm_router import LLMRouter

logger = logging.getLogger("android_agent.task_router")

DEFAULT_CLASSIFIER_MODELS = [
    "gemini-3.5-flash-lite",
    "gemini-3.1-flash-lite",
    "gemma-4-26b-a4b-it",
    "gemini-4-neon",
]

DEFAULT_TASK_PROFILES: Dict[str, Dict[str, Any]] = {
    "simple": {
        "label": "ساده و سریع (کمترین مصرف توکن)",
        "max_output_tokens": 900,
        "temperature": 0.1,
        "models": [
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemma-4-26b-a4b-it",
            "gemini-4-neon",
            "gemini-3.7-flash",
        ],
    },
    "general": {
        "label": "عمومی و موبایلی (متعادل)",
        "max_output_tokens": 1800,
        "temperature": 0.2,
        "models": [
            "gemini-4-neon",
            "gemini-3.7-flash",
            "gemini-3.6-flash",
            "gemini-3.5-flash-lite",
            "gemma-4-31b-it",
        ],
    },
    "coding": {
        "label": "کدنویسی، دیباگ و اسکریپت",
        "max_output_tokens": 3500,
        "temperature": 0.15,
        "models": [
            "gemini-4-neon",
            "gemini-3.1-pro-customtools",
            "gemini-3.7-flash",
            "gemini-3.8-flash",
            "gemini-pro-latest",
            "gemma-4-31b-it",
        ],
    },
    "complex": {
        "label": "تحلیل عمیق، معماری و بازبینی اجماع",
        "max_output_tokens": 4096,
        "temperature": 0.2,
        "models": [
            "gemini-3.1-pro",
            "gemini-pro-latest",
            "gemini-4-neon",
            "gemini-3.8-flash",
            "gemini-3.7-flash",
            "gemma-4-31b-it",
        ],
    },
}


@dataclass
class RoutePlan:
    category: str
    label: str
    classifier_used: str
    reason: str
    provider_chain: List[str]
    max_output_tokens: int
    temperature: float


class SmartTaskRouter:
    def __init__(self, llm: LLMRouter, routing_config: Dict[str, Any] | None = None) -> None:
        self.llm = llm
        cfg = routing_config or {}
        self.use_ai_classifier: bool = bool(cfg.get("use_ai_classifier", True))
        self.classifier_models: List[str] = list(cfg.get("classifier_models") or DEFAULT_CLASSIFIER_MODELS)
        self.profiles: Dict[str, Dict[str, Any]] = cfg.get("task_profiles") or DEFAULT_TASK_PROFILES

    def _heuristic_classify(self, title: str, instruction: str) -> tuple[str, str]:
        text = f"{title}\n{instruction}".lower()
        complex_kw = (
            "معماری", "طراحی سیستم", "اجماع", "تحلیل کامل", "چند ایجنت",
            "architecture", "consensus", "multi-agent", "review",
        )
        coding_kw = (
            "python", "php", "sql", "html", "css", "javascript", "api", "script",
            "code", "debug", "bash", "کد", "اسکریپت", "خطا", "سایت",
        )
        simple_kw = (
            "battery", "notify", "notification", "vibrate", "torch", "clipboard",
            "باتری", "اعلان", "نوتیفیکیشن", "چراغ", "ویبره", "مشخصات گوشی", "کلیپ‌بورد",
        )

        if any(k in text for k in complex_kw) or len(text) > 1200:
            return "complex", "تشخیص محلی: وظیفه تحلیلی/اجماع"
        if any(k in text for k in coding_kw):
            return "coding", "تشخیص محلی: کدنویسی/اسکریپت"
        if any(k in text for k in simple_kw) and len(text) < 400:
            return "simple", "تشخیص محلی: دستور سریع موبایلی"
        return "general", "تشخیص محلی: وظیفه عمومی"

    def _ai_classify(self, title: str, instruction: str) -> tuple[str, str, str]:
        compact_desc = f"Title: {title[:120]}\nTask: {instruction[:450]}"
        messages = [
            {
                "role": "system",
                "content": (
                    "Classify the task into ONE category for lowest-cost LLM routing:\n"
                    "- simple: phone battery/notification/clipboard/torch, short file/status check\n"
                    "- general: normal Q&A, summary, translation, basic multi-step\n"
                    "- coding: writing/fixing code, scripts, SQL, website checks\n"
                    "- complex: architecture, deep analysis, multi-agent planning, critical review\n"
                    'Reply ONLY JSON: {"c":"simple|general|coding|complex","r":"5-word Persian reason"}'
                ),
            },
            {"role": "user", "content": compact_desc},
        ]

        reply, used_provider = self.llm.chat(
            messages=messages,
            temperature=0.0,
            provider_order=self.classifier_models,
            max_tokens=45,
            strict_order_only=True,
        )

        cleaned = re.sub(r"<think>.*?</think>", "", reply, flags=re.DOTALL | re.IGNORECASE).strip()
        category = ""
        reason = ""

        match = re.search(r"\{.*?\}", cleaned, flags=re.DOTALL)
        if match:
            try:
                obj = json.loads(match.group(0))
                category = str(obj.get("c") or obj.get("category") or "").strip().lower()
                reason = str(obj.get("r") or obj.get("reason") or "").strip()
            except json.JSONDecodeError:
                pass

        if category not in ("simple", "general", "coding", "complex"):
            low = cleaned.lower()
            for cand in ("complex", "coding", "simple", "general"):
                if cand in low:
                    category = cand
                    break

        if category not in ("simple", "general", "coding", "complex"):
            raise ValueError(f"Unrecognized classifier output: {cleaned[:100]}")

        return category, reason or "تشخیص هوشمند مدل سبک", used_provider

    def plan_for_task(self, title: str, instruction: str, force_category: str = "") -> RoutePlan:
        if force_category in self.profiles:
            category = force_category
            reason = "دسته تعیین‌شده توسط سیستم"
            classifier_used = "forced"
        elif self.use_ai_classifier:
            try:
                category, reason, classifier_used = self._ai_classify(title, instruction)
            except Exception as exc:
                logger.warning("AI classifier failed (%s); falling back to zero-token heuristic.", exc)
                category, reason = self._heuristic_classify(title, instruction)
                classifier_used = "heuristic-fallback"
        else:
            category, reason = self._heuristic_classify(title, instruction)
            classifier_used = "heuristic-zero-token"

        profile = self.profiles.get(category) or self.profiles.get("general") or DEFAULT_TASK_PROFILES["general"]
        configured = set(self.llm.get_configured_names())
        chain = [m for m in profile.get("models", []) if m in configured]
        if not chain:
            chain = self.llm.get_configured_names()

        return RoutePlan(
            category=category,
            label=str(profile.get("label", category)),
            classifier_used=classifier_used,
            reason=reason,
            provider_chain=chain,
            max_output_tokens=int(profile.get("max_output_tokens", 1800)),
            temperature=float(profile.get("temperature", 0.2)),
        )
