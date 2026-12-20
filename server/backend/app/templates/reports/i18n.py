"""B7 P10 — i18n strings and view-model builder for the WeasyPrint health report.

Kept inline (rather than mirroring next-intl) because the PDF template is a
small, slow-changing surface. Any change here should be cross-checked with
`frontend/messages/{en,vi}.json` for consistency.

The JSON report contract keeps raw codes (`VITALS`, `STEPS_LOW`, `gio`) so the
web dashboard can translate them with next-intl; this module is the only place
those codes are turned into human-readable PDF text.
"""
from __future__ import annotations

import datetime
from typing import Any, Mapping
from zoneinfo import ZoneInfo

REPORT_DISPLAY_TZ = ZoneInfo("Asia/Ho_Chi_Minh")


_BASE: dict[str, Any] = {
    "status_labels": {
        "normal": "Normal",
        "warning": "Needs attention",
        "critical": "Action recommended",
    },
    "period_labels": {"7d": "Last 7 days", "30d": "Last 30 days", "90d": "Last 90 days"},
    "category_labels": {
        "vitals": "Vitals",
        "nutrition": "Nutrition",
        "activity": "Activity",
        "sleep": "Sleep",
        "bmi": "BMI & weight",
        "medication": "Medication adherence",
    },
    "summary_labels": {
        "VITALS": "Average daily heart rate over the period.",
        "NUTRITION": "Daily calories from logged meals.",
        "ACTIVITY": "Daily step count.",
        "SLEEP": "Nightly sleep duration.",
        "BMI": "Body mass index from weight and height.",
        "MEDICATION": "Share of scheduled doses marked as taken.",
    },
    "metric_labels": {
        "HEART_RATE": "Heart rate",
        "CALORIES": "Calories",
        "STEPS": "Steps",
        "SLEEP": "Sleep",
        "BMI": "BMI",
        "MEDICATION": "Medication",
    },
    "alert_messages": {
        "HEART_RATE_HIGH": "Latest heart rate {value} {unit} is above {threshold} {unit}.",
        "CALORIE_HIGH": "Latest daily intake {value} {unit} is above {threshold} {unit}.",
        "STEPS_LOW": "Latest daily steps {value} {unit} are below {threshold} {unit}.",
        "SLEEP_LOW": "Latest sleep {value} {unit} is below {threshold} {unit}.",
        "BMI_OVERWEIGHT": "BMI {value} {unit} is at or above {threshold} {unit}.",
        "MEDICATION_ADHERENCE_LOW": "Medication adherence {value}{unit} is below {threshold}{unit}.",
    },
    "unit_labels": {
        "bpm": "bpm",
        "kcal": "kcal",
        "steps": "steps",
        "gio": "h",
        "hours": "h",
        "kg/m2": "kg/m²",
        "%": "%",
        "ml": "ml",
        "kg": "kg",
        "cm": "cm",
    },
    "no_data_label": "No data",
    "sensitive_categories": ["medication"],
    "stat_average": "Average",
    "stat_min": "Min",
    "stat_max": "Max",
    "alerts_heading": "Alerts",
    "title": "HealthOS — Personal health report",
    "subtitle": "Generated for your records.",
    "generated_at": "Generated",
    "period_label": "Period",
    "phi_title": "Confidential health information",
    "phi_body": (
        "This document contains personal health information (PHI). Treat it as "
        "confidential. Do not share via email or unencrypted channels."
    ),
    "disclaimer": (
        "This report is informational only and does not replace professional medical advice. "
        "Consult a qualified clinician for any health decisions."
    ),
    "footer_brand": "HealthOS",
    "page": "Page",
    "audit_label": "Audit ID",
    "patient_heading": "Patient information",
    "patient_name": "Full name",
    "patient_dob": "Date of birth",
    "patient_age": "Age",
    "patient_gender": "Gender",
    "patient_height": "Height",
    "patient_weight": "Weight",
    "patient_bmi": "BMI",
    "gender_labels": {"male": "Male", "female": "Female", "other": "Other"},
    "bmi_categories": {
        "underweight": "Underweight",
        "normal": "Normal",
        "overweight": "Overweight",
        "obese": "Obese",
    },
    "emergency_heading": "Emergency medical information",
    "blood_type": "Blood type",
    "allergies": "Allergies",
    "nkda": "No known drug allergies",
    "chronic_conditions": "Chronic conditions",
    "emergency_contacts": "Emergency contacts",
    "not_recorded": "Not recorded",
    "medications_heading": "Current medications",
    "medication_name": "Medication",
    "medication_strength": "Strength",
    "medication_form": "Form",
    "medication_times": "Dose times",
    "no_medications": "No active medications.",
    "form_labels": {
        "tablet": "Tablet",
        "capsule": "Capsule",
        "liquid": "Liquid",
        "injection": "Injection",
        "drops": "Drops",
        "other": "Other",
    },
    "hydration_heading": "Hydration",
    "hydration_average": "Average daily intake",
    "hydration_days": "Days logged",
}

_VI_OVERRIDES: dict[str, Any] = {
    "status_labels": {
        "normal": "Bình thường",
        "warning": "Cần chú ý",
        "critical": "Cần can thiệp",
    },
    "period_labels": {"7d": "7 ngày qua", "30d": "30 ngày qua", "90d": "90 ngày qua"},
    "category_labels": {
        "vitals": "Chỉ số sinh tồn",
        "nutrition": "Dinh dưỡng",
        "activity": "Hoạt động",
        "sleep": "Giấc ngủ",
        "bmi": "BMI & cân nặng",
        "medication": "Tuân thủ thuốc",
    },
    "summary_labels": {
        "VITALS": "Nhịp tim trung bình theo ngày trong kỳ.",
        "NUTRITION": "Năng lượng nạp vào mỗi ngày từ các bữa ăn đã ghi.",
        "ACTIVITY": "Số bước chân mỗi ngày.",
        "SLEEP": "Thời lượng ngủ mỗi đêm.",
        "BMI": "Chỉ số khối cơ thể theo cân nặng và chiều cao.",
        "MEDICATION": "Tỷ lệ liều thuốc theo lịch đã được đánh dấu là đã uống.",
    },
    "metric_labels": {
        "HEART_RATE": "Nhịp tim",
        "CALORIES": "Năng lượng",
        "STEPS": "Bước chân",
        "SLEEP": "Giấc ngủ",
        "BMI": "BMI",
        "MEDICATION": "Thuốc",
    },
    "alert_messages": {
        "HEART_RATE_HIGH": "Nhịp tim gần nhất {value} {unit} cao hơn ngưỡng {threshold} {unit}.",
        "CALORIE_HIGH": "Năng lượng nạp gần nhất {value} {unit} vượt ngưỡng {threshold} {unit}.",
        "STEPS_LOW": "Số bước gần nhất {value} {unit} thấp hơn mục tiêu {threshold} {unit}.",
        "SLEEP_LOW": "Giấc ngủ gần nhất {value} {unit} ít hơn {threshold} {unit}.",
        "BMI_OVERWEIGHT": "BMI {value} {unit} từ ngưỡng {threshold} {unit} trở lên.",
        "MEDICATION_ADHERENCE_LOW": "Tỷ lệ tuân thủ thuốc {value}{unit} thấp hơn {threshold}{unit}.",
    },
    "unit_labels": {
        "bpm": "bpm",
        "kcal": "kcal",
        "steps": "bước",
        "gio": "giờ",
        "hours": "giờ",
        "kg/m2": "kg/m²",
        "%": "%",
        "ml": "ml",
        "kg": "kg",
        "cm": "cm",
    },
    "no_data_label": "Không có dữ liệu",
    "stat_average": "Trung bình",
    "stat_min": "Thấp nhất",
    "stat_max": "Cao nhất",
    "alerts_heading": "Cảnh báo",
    "title": "HealthOS — Báo cáo sức khoẻ cá nhân",
    "subtitle": "Tạo riêng cho hồ sơ của bạn.",
    "generated_at": "Tạo lúc",
    "period_label": "Kỳ",
    "phi_title": "Thông tin sức khoẻ cá nhân",
    "phi_body": (
        "Tài liệu này chứa thông tin sức khoẻ cá nhân (PHI). Vui lòng giữ bảo mật. "
        "Không gửi qua email hay các kênh không mã hoá."
    ),
    "disclaimer": (
        "Báo cáo này chỉ mang tính tham khảo và không thay thế tư vấn y khoa chuyên nghiệp. "
        "Hãy tham khảo ý kiến bác sĩ trước khi đưa ra quyết định sức khoẻ."
    ),
    "footer_brand": "HealthOS",
    "page": "Trang",
    "audit_label": "Mã kiểm tra",
    "patient_heading": "Thông tin bệnh nhân",
    "patient_name": "Họ và tên",
    "patient_dob": "Ngày sinh",
    "patient_age": "Tuổi",
    "patient_gender": "Giới tính",
    "patient_height": "Chiều cao",
    "patient_weight": "Cân nặng",
    "patient_bmi": "BMI",
    "gender_labels": {"male": "Nam", "female": "Nữ", "other": "Khác"},
    "bmi_categories": {
        "underweight": "Thiếu cân",
        "normal": "Bình thường",
        "overweight": "Thừa cân",
        "obese": "Béo phì",
    },
    "emergency_heading": "Thông tin y tế khẩn cấp",
    "blood_type": "Nhóm máu",
    "allergies": "Dị ứng",
    "nkda": "Không có dị ứng thuốc đã biết",
    "chronic_conditions": "Bệnh nền",
    "emergency_contacts": "Liên hệ khẩn cấp",
    "not_recorded": "Chưa ghi nhận",
    "medications_heading": "Thuốc đang sử dụng",
    "medication_name": "Tên thuốc",
    "medication_strength": "Hàm lượng",
    "medication_form": "Dạng",
    "medication_times": "Giờ uống",
    "no_medications": "Không có thuốc đang sử dụng.",
    "form_labels": {
        "tablet": "Viên nén",
        "capsule": "Viên nang",
        "liquid": "Dung dịch",
        "injection": "Tiêm",
        "drops": "Nhỏ giọt",
        "other": "Khác",
    },
    "hydration_heading": "Lượng nước uống",
    "hydration_average": "Trung bình mỗi ngày",
    "hydration_days": "Số ngày có ghi nhận",
}


def i18n_for(locale: str) -> Mapping[str, Any]:
    if locale.lower().startswith("vi"):
        merged = {**_BASE, **_VI_OVERRIDES}
        # Nested dicts also need merging so a missing VI key falls back to EN.
        for key, value in _BASE.items():
            if isinstance(value, dict) and isinstance(_VI_OVERRIDES.get(key), dict):
                merged[key] = {**value, **_VI_OVERRIDES[key]}
        merged["locale"] = "vi"
        return merged
    return {**_BASE, "locale": "en"}


# Decimals shown per unit; integers for counts, one decimal for the rest.
_UNIT_DECIMALS = {"steps": 0, "kcal": 0, "bpm": 0, "%": 0, "ml": 0}


def format_number(value: Any, unit: str, locale: str) -> str:
    """Locale-aware number: `6,000` / `72.5` (en) and `6.000` / `72,5` (vi)."""
    try:
        number = float(value)
    except (TypeError, ValueError):
        return str(value)
    decimals = _UNIT_DECIMALS.get(unit, 1)
    text = f"{number:,.{decimals}f}"
    if decimals and text.endswith("0") and "." in text:
        text = text.rstrip("0").rstrip(".")
    if locale == "vi":
        text = text.replace(",", "\x00").replace(".", ",").replace("\x00", ".")
    return text


def format_generated_at(raw: Any) -> str:
    """Render an ISO/aware timestamp as `dd/MM/yyyy HH:mm` in Asia/Ho_Chi_Minh."""
    if isinstance(raw, datetime.datetime):
        moment = raw
    elif isinstance(raw, str):
        try:
            moment = datetime.datetime.fromisoformat(raw.replace("Z", "+00:00"))
        except ValueError:
            return raw
    else:
        return ""
    if moment.tzinfo is None:
        moment = moment.replace(tzinfo=datetime.timezone.utc)
    return moment.astimezone(REPORT_DISPLAY_TZ).strftime("%d/%m/%Y %H:%M")


def _format_date(raw: Any) -> str | None:
    if not isinstance(raw, str) or not raw:
        return None
    try:
        return datetime.date.fromisoformat(raw[:10]).strftime("%d/%m/%Y")
    except ValueError:
        return None


def _age_years(raw_dob: Any, today: datetime.date) -> int | None:
    if not isinstance(raw_dob, str) or not raw_dob:
        return None
    try:
        dob = datetime.date.fromisoformat(raw_dob[:10])
    except ValueError:
        return None
    return today.year - dob.year - ((today.month, today.day) < (dob.month, dob.day))


def _bmi_category(bmi: float) -> str:
    if bmi < 18.5:
        return "underweight"
    if bmi < 25:
        return "normal"
    if bmi < 30:
        return "overweight"
    return "obese"


def _unit_label(i18n: Mapping[str, Any], unit: str) -> str:
    return i18n["unit_labels"].get(unit, unit)


def localize_alert(alert: Mapping[str, Any], i18n: Mapping[str, Any]) -> str:
    """Turn an alert code + params into a sentence; never leaks the raw code."""
    code = str(alert.get("alert_code") or alert.get("message") or "")
    template = i18n["alert_messages"].get(code)
    params = alert.get("alert_params") if isinstance(alert.get("alert_params"), dict) else {}
    unit = str(params.get("unit") or alert.get("unit") or "")
    locale = str(i18n.get("locale", "en"))
    value = params.get("value", alert.get("value"))
    threshold = params.get("threshold", alert.get("threshold"))
    if template is None:
        metric = i18n["metric_labels"].get(str(alert.get("metric") or ""), "")
        return f"{metric}: {format_number(value, unit, locale)} {_unit_label(i18n, unit)}".strip()
    return template.format(
        value=format_number(value, unit, locale),
        threshold=format_number(threshold, unit, locale),
        unit=_unit_label(i18n, unit),
    )


def build_report_view(
    report: Mapping[str, Any],
    params: Mapping[str, Any],
    i18n: Mapping[str, Any],
) -> dict[str, Any]:
    """Pre-localized, PHI-gated view model consumed by `health-report.html.j2`.

    Sections outside `params.sections` are dropped, sensitive categories are
    dropped unless `params.include_sensitive`, and empty sections render the
    localized "no data" label instead of zeros.
    """
    locale = str(i18n.get("locale", "en"))
    selected = set(params.get("sections") or [])
    include_sensitive = bool(params.get("include_sensitive"))
    sensitive = set(i18n["sensitive_categories"])

    def visible(category: str) -> bool:
        return category in selected and (include_sensitive or category not in sensitive)

    sections: list[dict[str, Any]] = []
    visible_categories: set[str] = set()
    for section in report.get("sections") or []:
        category = str(section.get("category") or "")
        if not visible(category):
            continue
        visible_categories.add(category)
        stats = section.get("stats") or {}
        unit = str(stats.get("unit") or "")
        has_data = bool(stats.get("has_data", stats.get("sample_count", 0)))
        stat_values = None
        if has_data:
            stat_values = {
                key: format_number(stats.get(key), unit, locale) for key in ("average", "min", "max")
            }
        code = str(section.get("section_code") or section.get("summary") or "")
        sections.append(
            {
                "category": category,
                "label": i18n["category_labels"].get(category, category),
                "summary": i18n["summary_labels"].get(code, ""),
                "has_data": has_data,
                "stats": stat_values,
                "unit": _unit_label(i18n, unit),
                "alerts": [
                    {"severity": a.get("severity"), "text": localize_alert(a, i18n)}
                    for a in section.get("alerts") or []
                ],
            }
        )

    category_by_metric = {
        "HEART_RATE": "vitals",
        "CALORIES": "nutrition",
        "STEPS": "activity",
        "SLEEP": "sleep",
        "BMI": "bmi",
        "MEDICATION": "medication",
    }
    alerts = [
        {
            "severity": a.get("severity"),
            "metric": i18n["metric_labels"].get(str(a.get("metric") or ""), ""),
            "text": localize_alert(a, i18n),
        }
        for a in report.get("alerts") or []
        if category_by_metric.get(str(a.get("metric") or "")) in visible_categories
    ]

    patient = _patient_view(report, i18n, locale)
    hydration = report.get("hydration") if isinstance(report.get("hydration"), dict) else None
    hydration_view = None
    if hydration is not None:
        hydration_view = {
            "has_data": bool(hydration.get("has_data")),
            "average": format_number(hydration.get("average_ml", 0), "ml", locale),
            "days": int(hydration.get("days_logged") or 0),
        }

    return {
        "generated_at": format_generated_at(report.get("generated_at")),
        "status_label": i18n["status_labels"].get(str(report.get("status")), ""),
        "period_label": i18n["period_labels"].get(str(report.get("period")), str(report.get("period") or "")),
        "sections": sections,
        "alerts": alerts,
        "patient": patient,
        "hydration": hydration_view,
    }


def _patient_view(report: Mapping[str, Any], i18n: Mapping[str, Any], locale: str) -> dict[str, Any] | None:
    header = report.get("clinical_header")
    if not isinstance(header, dict):
        return None
    today = datetime.datetime.now(REPORT_DISPLAY_TZ).date()
    height = header.get("height_cm")
    weight = header.get("weight_kg")
    bmi_text = None
    if isinstance(height, (int, float)) and isinstance(weight, (int, float)) and height > 0 and weight > 0:
        bmi = weight / ((height / 100) ** 2)
        bmi_text = f"{format_number(bmi, 'kg/m2', locale)} ({i18n['bmi_categories'][_bmi_category(bmi)]})"
    gender = header.get("gender")
    view: dict[str, Any] = {
        "full_name": header.get("full_name"),
        "date_of_birth": _format_date(header.get("date_of_birth")),
        "age": _age_years(header.get("date_of_birth"), today),
        "gender": i18n["gender_labels"].get(str(gender), str(gender)) if gender else None,
        "height": f"{format_number(height, 'cm', locale)} cm" if isinstance(height, (int, float)) else None,
        "weight": f"{format_number(weight, 'kg', locale)} kg" if isinstance(weight, (int, float)) else None,
        "bmi": bmi_text,
        "emergency": None,
        "medications": None,
    }
    emergency = header.get("emergency")
    if isinstance(emergency, dict):
        contacts = []
        for contact in emergency.get("contacts") or []:
            parts = [contact.get("name") or ""]
            if contact.get("relationship"):
                parts[0] = f"{parts[0]} ({contact['relationship']})".strip()
            if contact.get("phone"):
                parts.append(str(contact["phone"]))
            contacts.append(" · ".join(p for p in parts if p))
        allergies = list(emergency.get("allergies") or [])
        if allergies:
            allergies_text = ", ".join(allergies)
        elif emergency.get("nkda_confirmed"):
            allergies_text = i18n["nkda"]
        else:
            allergies_text = i18n["not_recorded"]
        view["emergency"] = {
            "blood_type": emergency.get("blood_type") or i18n["not_recorded"],
            "allergies": allergies_text,
            "chronic_conditions": ", ".join(emergency.get("chronic_conditions") or []) or i18n["not_recorded"],
            "contacts": contacts,
        }
    medications = header.get("medications")
    if isinstance(medications, list):
        view["medications"] = [
            {
                "name": med.get("name"),
                "strength": med.get("strength") or "",
                "form": i18n["form_labels"].get(str(med.get("form") or ""), med.get("form") or ""),
                "times": ", ".join(med.get("times") or []),
            }
            for med in medications
        ]
    return view
