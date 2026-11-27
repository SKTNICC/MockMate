from __future__ import annotations

import uuid

from fastapi.testclient import TestClient
from sqlalchemy import select
from sqlalchemy.orm.attributes import flag_modified

from app.core.config import Settings
from app.models import InterviewReport as InterviewReportRow
from app.models import InterviewSession
from tests.conftest import auth, issue_token, new_key, wait_job
from tests.m2_helpers import create_confirmed_plan, detail, start_interview
from tests.m3_helpers import (
    finish_voice_interview,
    speech,
    transcribe,
    upload_pcm,
    voice_draft,
    pcm_answer,
)
from tests.test_contract_conformance import validate


def _start_video_interview(client: TestClient, token: str, plan: dict):
    return client.post(
        f"/v1/plans/{plan['id']}/interviews",
        json={
            "plan_revision": plan["revision"],
            "external_processing_consent": True,
            "mode": "video",
            "audio_processing_consent": True,
        },
        headers={**auth(token), "Idempotency-Key": new_key()},
    )


def test_video_start_requires_consent_and_speech_config(
    client: TestClient, worker, db, monkeypatch
) -> None:
    _, token = issue_token(client)
    _prep, plan = create_confirmed_plan(client, token, worker, count=2)

    no_audio_consent = client.post(
        f"/v1/plans/{plan['id']}/interviews",
        json={
            "plan_revision": plan["revision"],
            "external_processing_consent": True,
            "mode": "video",
            "audio_processing_consent": False,
        },
        headers={**auth(token), "Idempotency-Key": new_key()},
    )
    assert no_audio_consent.status_code == 400, no_audio_consent.text
    assert no_audio_consent.json()["error"]["code"] == "AUDIO_CONSENT_REQUIRED"

    with monkeypatch.context() as mp:
        mp.setattr(Settings, "speech_available", property(lambda self: False))
        no_speech = _start_video_interview(client, token, plan)
        assert no_speech.status_code == 503, no_speech.text
        assert no_speech.json()["error"]["code"] == "SPEECH_NOT_CONFIGURED"

    started = _start_video_interview(client, token, plan)
    assert started.status_code == 201, started.text
    start_body = started.json()
    validate("InterviewStartReceipt", start_body)
    assert start_body["mode"] == "video"

    session_id = start_body["session_id"]
    session_row = db.get(InterviewSession, uuid.UUID(session_id))
    assert session_row is not None
    assert session_row.mode == "video"
    assert session_row.audio_consent_version == "m4-video-processing-v1"

    body = detail(client, token, session_id)
    validate("InterviewDetail", body)
    assert body["mode"] == "video"
    assert "本地" in body["opening_text"]
    assert "不上传" in body["opening_text"]

    history = client.get("/v1/interviews", headers=auth(token)).json()
    validate("InterviewHistory", history)
    assert history["items"][0]["session_id"] == session_id
    assert history["items"][0]["mode"] == "video"


def test_video_same_plan_preserves_original_mode(
    client: TestClient, worker
) -> None:
    _, token = issue_token(client)
    _prep1, plan_video = create_confirmed_plan(client, token, worker, count=2)
    started_video = _start_video_interview(client, token, plan_video)
    assert started_video.status_code == 201, started_video.text
    video_sid = started_video.json()["session_id"]

    reopened_as_text = client.post(
        f"/v1/plans/{plan_video['id']}/interviews",
        json={"plan_revision": plan_video["revision"], "external_processing_consent": True},
        headers={**auth(token), "Idempotency-Key": new_key()},
    )
    assert reopened_as_text.status_code == 200, reopened_as_text.text
    assert reopened_as_text.json()["session_id"] == video_sid
    assert reopened_as_text.json()["mode"] == "video"

    _prep2, plan_text = create_confirmed_plan(client, token, worker, count=2)
    started_text = start_interview(client, token, plan_text)
    assert started_text["mode"] == "text"
    reopened_as_video = _start_video_interview(client, token, plan_text)
    assert reopened_as_video.status_code == 200, reopened_as_video.text
    assert reopened_as_video.json()["session_id"] == started_text["session_id"]
    assert reopened_as_video.json()["mode"] == "text"


def test_video_full_voice_reuse_report_mode_and_legacy_fallback(
    client: TestClient, worker, db
) -> None:
    _, token = issue_token(client)
    _prep, plan = create_confirmed_plan(client, token, worker, count=2)
    started = _start_video_interview(client, token, plan)
    assert started.status_code == 201, started.text
    session_id = started.json()["session_id"]

    opening_res = speech(client, token, session_id, segment="opening")
    assert opening_res.status_code in (200, 202), opening_res.text
    opening_asset = opening_res.json()
    if opening_asset["status"] != "ready":
        wait_job(client, token, opening_asset["job_id"], worker, attempts=8)
    wav_res = client.get(
        f"/v1/speech-assets/{opening_asset['id']}/content", headers=auth(token)
    )
    assert wav_res.status_code == 200
    assert wav_res.headers["content-type"].startswith("audio/wav")

    current = detail(client, token, session_id)
    turn = current["current_turn"]
    turn_speech = speech(client, token, session_id, segment="turn", turn_id=turn["turn_id"])
    assert turn_speech.status_code in (200, 202), turn_speech.text
    if turn_speech.json()["status"] != "ready":
        wait_job(client, token, turn_speech.json()["job_id"], worker, attempts=8)

    draft = voice_draft(client, token, session_id, turn["turn_id"])
    assert draft["voice_revision"] == 0
    uploaded = upload_pcm(
        client,
        token,
        session_id,
        turn["turn_id"],
        session_revision=current["revision"],
        expected_voice_revision=0,
        pcm=pcm_answer(1.0),
    )
    assert uploaded.status_code == 201, uploaded.text
    transcript = transcribe(
        client,
        token,
        uploaded.json()["audio"]["id"],
        expected_voice_revision=uploaded.json()["voice_revision"],
        worker=worker,
    )
    assert transcript["status"] == "ready"

    ended = finish_voice_interview(client, token, worker, session_id)
    assert ended["status"] == "ended"
    assert ended["mode"] == "video"
    assert "本地按题录像" in (ended["closing_text"] or "")

    closing_res = speech(client, token, session_id, segment="closing")
    assert closing_res.status_code in (200, 202), closing_res.text

    report_job = wait_job(client, token, ended["report_job"]["id"], worker, attempts=8)
    assert report_job["state"] == "succeeded", report_job
    report_res = client.get(f"/v1/interviews/{session_id}/report", headers=auth(token))
    assert report_res.status_code == 200, report_res.text
    report_body = report_res.json()
    validate("InterviewReport", report_body)
    assert report_body["mode"] == "video"

    # 兼容验证：模拟历史报告 payload 缺少 mode 键，服务端读取时应从 session.mode 补齐。
    report_row = db.scalars(
        select(InterviewReportRow).where(
            InterviewReportRow.session_id == uuid.UUID(session_id)
        )
    ).one()
    legacy_payload = dict(report_row.payload)
    legacy_payload.pop("mode", None)
    report_row.payload = legacy_payload
    flag_modified(report_row, "payload")
    db.commit()

    compat_res = client.get(f"/v1/interviews/{session_id}/report", headers=auth(token))
    assert compat_res.status_code == 200, compat_res.text
    assert compat_res.json()["mode"] == "video"
