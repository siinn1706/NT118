"""SMTP failures are classified by whether the server could have accepted the message."""
import smtplib

import pytest

from app.adapters import email_client
from app.core.config import settings


class _FakeSmtp:
    def __init__(self, error: Exception):
        self._error = error

    def __enter__(self):
        return self

    def __exit__(self, *_exc):
        return False

    def starttls(self):
        return None

    def login(self, *_args):
        return None

    def send_message(self, _msg):
        raise self._error


@pytest.fixture
def smtp_settings(monkeypatch):
    monkeypatch.setattr(settings, "smtp_host", "smtp.example.test")
    monkeypatch.setattr(settings, "smtp_user", "user")
    monkeypatch.setattr(settings, "smtp_password", "secret")


@pytest.mark.parametrize(
    "error",
    [
        smtplib.SMTPSenderRefused(451, b"try later", "from@example.test"),
        smtplib.SMTPRecipientsRefused({"to@example.test": (450, b"mailbox busy")}),
    ],
)
def test_refusal_before_data_is_safe_to_retry(monkeypatch, smtp_settings, error):
    monkeypatch.setattr(email_client.smtplib, "SMTP", lambda *_a, **_k: _FakeSmtp(error))
    with pytest.raises(email_client.SmtpPreDataError):
        email_client.send_email("to@example.test", "s", "body")


def test_failure_during_data_may_have_been_delivered(monkeypatch, smtp_settings):
    error = smtplib.SMTPDataError(451, b"aborted")
    monkeypatch.setattr(email_client.smtplib, "SMTP", lambda *_a, **_k: _FakeSmtp(error))
    with pytest.raises(email_client.SmtpPostDataError):
        email_client.send_email("to@example.test", "s", "body")
