"""add M4 video interview mode constraint

Revision ID: d4e5f6a7b8c9
Revises: c3d4e5f6a7b8
Create Date: 2026-11-24
"""

from __future__ import annotations

from typing import Sequence, Union

from alembic import op

revision: str = "d4e5f6a7b8c9"
down_revision: Union[str, None] = "c3d4e5f6a7b8"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None


def upgrade() -> None:
    # M4 视频场与语音场共用音频/播报数据模型，仅扩展会话 mode；
    # 既有 ck_interview_audio_consent 已要求非 text 模式必须具备音频处理同意记录。
    op.drop_constraint("ck_interview_mode", "interview_sessions", type_="check")
    op.create_check_constraint(
        "ck_interview_mode",
        "interview_sessions",
        "mode in ('text','voice','video')",
    )


def downgrade() -> None:
    op.drop_constraint("ck_interview_mode", "interview_sessions", type_="check")
    op.create_check_constraint(
        "ck_interview_mode",
        "interview_sessions",
        "mode in ('text','voice')",
    )
