import httpx

from aurora.memory.manager import MemoryManager
from aurora.tool_plugins.apps import AppsTool
from aurora.tool_plugins.briefing import BriefingTool
from aurora.tool_plugins.calculator import CalculatorTool
from aurora.tool_plugins.files import FilesTool
from aurora.tool_plugins.schedule import ScheduleTool
from aurora.tool_plugins.camera import CameraTool
from aurora.tool_plugins.devices import DevicesTool
from aurora.tool_plugins.reminders import RemindersTool
from aurora.tool_plugins.todos import TodoTool
from aurora.tool_plugins.research_assistant import ResearchAssistantTool
from aurora.tool_plugins.documents import DocumentsTool
from aurora.tool_plugins.episodes_tool import EpisodesTool
from aurora.tool_plugins.knowledge import KnowledgeTool
from aurora.tool_plugins.memory_tools import ForgetTool, MemoryControlTool, RecallTool, RememberTool
from aurora.tool_plugins.routines_tool import RoutinesTool
from aurora.tool_plugins.numbers import NumbersTool
from aurora.tool_plugins.news import NewsTool
from aurora.tool_plugins.gmail import GmailTool
from aurora.tool_plugins.gmail_reply import GmailReplyTool
from aurora.tool_plugins.develop import DevelopTool
from aurora.tool_plugins.research import ArxivTool, WikipediaTool
from aurora.tool_plugins.sensors import HealthTool, SensorsTool
from aurora.sensors.hub import SensorHub
from aurora.tool_plugins.weather import WeatherTool
from aurora.tools.tool import BaseTool


def default_tools(
    memory: MemoryManager,
    http_client: httpx.Client | None = None,
) -> list[BaseTool]:
    """The tools AURORA ships with."""
    hub = SensorHub(client=http_client)   # Shared by the room and health tools.
    return [
        CalculatorTool(),
        NumbersTool(),
        RememberTool(memory),
        RecallTool(memory),
        ForgetTool(memory),
        MemoryControlTool(memory),
        EpisodesTool(),
        RoutinesTool(),
        WeatherTool(http_client),
        WikipediaTool(http_client),
        ArxivTool(http_client),
        NewsTool(),
        gmail := GmailTool(),
        GmailReplyTool(gmail),
        DevelopTool(),
        DocumentsTool(),
        KnowledgeTool(),
        CameraTool(),
        SensorsTool(hub),
        HealthTool(hub),
        DevicesTool(client=http_client),
        RemindersTool(),
        TodoTool(),
        AppsTool(),
        FilesTool(),
        ScheduleTool(),
        ResearchAssistantTool(),
        BriefingTool(),
    ]
