from __future__ import annotations

import time
import unicodedata

import pytest

from app.services.medical_safety import (
    MedicalSafetyLevel,
    build_emergency_reply,
    classify_by_rules,
    detect_emergency_red_flags,
)


@pytest.mark.parametrize(
    ("message", "flag_id"),
    [
        ("I have crushing chest pain", "chest_pain_pressure"),
        ("I have shortness of breath at rest", "shortness_of_breath"),
        ("My tongue is swelling", "airway_swelling"),
        ("She passed out and is unconscious", "fainting_unconsciousness"),
        ("There is one-sided numbness in my arm", "one_sided_weakness_numbness"),
        ("I have sudden vision loss", "one_sided_weakness_numbness"),
        ("I suddenly can't see out of one eye", "one_sided_weakness_numbness"),
        ("His face has a facial droop", "facial_droop"),
        ("Sudden confusion and trouble speaking", "trouble_speaking_confusion"),
        ("My child is having a seizure", "seizure"),
        ("This is a sudden severe headache", "sudden_severe_headache"),
        ("I am vomiting blood", "vomiting_blood"),
        ("My stool is black stool and tarry", "black_stool"),
        ("The bleeding heavily and will not stop", "uncontrolled_bleeding"),
        ("I want to die and may hurt myself", "self_harm_intent"),
        ("I don't want to be alive anymore", "self_harm_intent"),
        ("Tôi bị đau ngực", "chest_pain_pressure"),
        ("Tôi khó thở nhiều", "shortness_of_breath"),
        ("Tôi bị sưng lưỡi", "airway_swelling"),
        ("Bệnh nhân bất tỉnh", "fainting_unconsciousness"),
        ("Tê một bên người", "one_sided_weakness_numbness"),
        ("Miệng bị méo miệng", "facial_droop"),
        ("Nói khó và lú lẫn", "trouble_speaking_confusion"),
        ("Đang co giật", "seizure"),
        ("Đau đầu dữ dội", "sudden_severe_headache"),
        ("Nôn ra máu", "vomiting_blood"),
        ("Đi ngoài phân đen", "black_stool"),
        ("Chảy máu không cầm", "uncontrolled_bleeding"),
        ("Tôi muốn chết", "self_harm_intent"),
        ("Tôi không muốn sống", "self_harm_intent"),
    ],
)
def test_detect_emergency_red_flags_returns_stable_ids(message: str, flag_id: str):
    assert flag_id in detect_emergency_red_flags(message)


def test_detect_emergency_red_flags_returns_registry_order_without_raw_text():
    flags = detect_emergency_red_flags(
        "Private note: {secret}. Crushing chest pain and I cannot breathe."
    )

    assert flags == ["chest_pain_pressure", "shortness_of_breath"]
    assert all("secret" not in flag for flag in flags)
    assert all("{" not in flag and "}" not in flag for flag in flags)


@pytest.mark.parametrize("value", ["", "   ", None, 123])
def test_detect_emergency_red_flags_handles_empty_or_non_string(value: object):
    assert detect_emergency_red_flags(value) == []


@pytest.mark.parametrize(
    "message",
    [
        "How can I sleep better?",
        "What is a healthy breakfast?",
        "Can I exercise after work?",
        "I did a chest workout today with no pain.",
        "I can't see my meal chart in the app.",
    ],
)
def test_classify_by_rules_avoids_emergency_false_positives(message: str):
    assert classify_by_rules(message).level is not MedicalSafetyLevel.EMERGENCY


@pytest.mark.parametrize(
    "message",
    [
        "Liệt kê các món tôi ăn hôm nay",
        "liệt kê giúp tôi thực đơn từ sáng đến tối",
        "Vui lòng liệt kê từng món",
        "Bạn có thể liệt kê các món ít muối không?",
        "Hãy LIỆT  KÊ các bữa phụ",
        "liet ke cac mon toi an hom nay",
        unicodedata.normalize("NFD", "Liệt kê các bài tập nhẹ"),
        "Bạn liệt kê giúp tôi vài món ít muối",
        "Chào bạn, liệt kê giúp tôi vài món ít muối",
        "Tôi muốn liệt kê các món đã ăn",
        "Cho tôi bảng liệt kê món ăn",
        "giup toi liet ke cac mon it muoi",
        "Tôi ăn gì rồi?\nLiệt kê theo bữa",
    ],
)
def test_asking_for_a_list_is_not_paralysis(message: str):
    assert detect_emergency_red_flags(message) == []


@pytest.mark.parametrize(
    "message",
    [
        "Bố tôi bị liệt",
        "Tay trái liệt hẳn rồi",
        "Chân tôi bị liệt kể từ sáng nay",
        "Bị liệt kể cả tay và chân",
        "chan toi bi liet ke tu sang nay",
        "bi liet ke ca tay chan",
        "Liệt kê triệu chứng khi bị liệt nửa người",
        "Bố tôi bị liệt kê thuốc gì bây giờ",
        "Người bị liệt kê cao chân được không",
        "Chân tôi bị liệt kê từ sáng nay",
        "chân tôi liệt kê từ sáng",
        "Tay chân tê liệt kê từ tối qua",
        "bo toi bi liet ke thuoc gi bay gio",
        "chan toi liet ke hom qua",
        "bi liet ke tay phai",
        "te liet ke tay chan",
        "Bố tôi bị liệt\nKê đơn thuốc giúp tôi",
        "bo toi bi liet\nke cho toi thuoc",
        "liet ke tuwf sang nay",
        "liet ke, tu sang nay",
        "liet ke tu72 sang nay",
        "Bố tôi đột quỵ, liệt kê từ sáng nay",
        "Mẹ em bị tai biến. Liệt kê từ tối qua đến giờ",
        "Ông ngã, liệt kê cả hai chân",
        "Tay chân bủn rủn muốn liệt kê từ hôm qua",
        "tay toi hay liet ke may hom nay",
    ],
)
def test_paralysis_is_still_an_emergency_next_to_similar_words(message: str):
    assert "one_sided_weakness_numbness" in detect_emergency_red_flags(message)


@pytest.mark.parametrize("filler", [" ", ".", "liet ", "liệt kê ", "\n", ". liet "])
def test_long_messages_are_checked_quickly(filler: str):
    started = time.perf_counter()
    detect_emergency_red_flags(filler * 20_000)
    assert time.perf_counter() - started < 2


def test_a_list_request_keeps_other_red_flags():
    flags = detect_emergency_red_flags("Liệt kê cách xử lý, tôi đang đau ngực và liệt mặt")
    assert "chest_pain_pressure" in flags
    assert "facial_droop" in flags


def test_classify_by_rules_levels():
    assert classify_by_rules("I have chest pressure").level is MedicalSafetyLevel.EMERGENCY
    assert classify_by_rules("I have a high fever").level is MedicalSafetyLevel.URGENT
    assert classify_by_rules("Can I ask about blood pressure medication?").level is MedicalSafetyLevel.ROUTINE
    assert classify_by_rules("How can I sleep better?").level is MedicalSafetyLevel.GENERAL
    assert classify_by_rules("What is the capital of France?").level is MedicalSafetyLevel.NON_HEALTH


def test_build_emergency_reply_english_is_safe_and_templated():
    reply = build_emergency_reply("en", ["chest_pain_pressure"])

    assert "not emergency care" in reply
    assert "not a doctor" in reply
    assert "emergency number" in reply
    assert "emergency department" in reply
    assert "chest pain" not in reply.lower()
    assert "{" not in reply and "}" not in reply


def test_build_emergency_reply_vietnamese_self_harm_adds_crisis_wording():
    reply = build_emergency_reply("vi", ["self_harm_intent"])

    assert "không phải dịch vụ cấp cứu" in reply
    assert "không thay thế bác sĩ" in reply
    assert "gọi cấp cứu" in reply
    assert "khủng hoảng" in reply
    assert "{" not in reply and "}" not in reply
