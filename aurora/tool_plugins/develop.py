"""
Self-development from Chat: "AURORA, change your code so that …", "improve yourself: …".
AURORA repeats the request and starts the task only after your yes; the result waits on the Develop
page (fence, tests, your Apply). Without the Develop page running (no window), it says so.
"""

from __future__ import annotations

from aurora.kernel.permissions import Permission
from aurora.tools.result import ToolResult
from aurora.tools.tool import BaseTool

COMPONENT = "Develop"


class DevelopTool(BaseTool):
    required_permissions = (Permission.SELF_DEVELOP,)

    def __init__(self):
        super().__init__(COMPONENT)

    def execute(self, request: str = "", **_) -> ToolResult:
        from aurora.develop import manager
        developer = manager.current
        request = " ".join(str(request).split())
        if not request:
            return ToolResult(False, "What should I change about myself?")
        if developer is None:
            return ToolResult(False, "Self-development runs from AURORA's window (the Develop page).")
        ok, why = developer.ready()
        if not ok:
            return ToolResult(False, why)

        def go():
            task = developer.ask(request)
            return ToolResult(True, f"Started task #{task.id}. Claude Code works on a separate copy of my code; the "
                                    "fence and the tests check it, and it waits on the Develop page for your Apply.")

        return ToolResult(True, f"I'll ask Claude Code to change my code: \"{request}\". It can't touch protected areas "
                                "(permissions, internet, Gmail, the phone link, alerts, settings, the build), uses your "
                                "Claude plan, and nothing changes until you approve it. Start? (yes / no)", confirm=go)
