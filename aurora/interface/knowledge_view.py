"""
Knowledge Centre: research projects (from the research log), saved
notes, and your to-do list (shared with the phone).

Your files are on the Documents page (browse, preview, Smart search,
summaries), and questions about your documents are answered in Chat
("what do my notes say about dark matter?"), quoted with their sources.
"""

from PySide6.QtCore import Qt
from PySide6.QtWidgets import (
    QHBoxLayout, QLineEdit, QListWidget, QListWidgetItem, QMessageBox, QPushButton, QSplitter, QTabWidget,
    QTextBrowser, QVBoxLayout, QWidget,
)

from aurora.automation.todos import TodoError, TodoStore

from aurora.interface.components.base_view import BaseView
from aurora.interface.components.widgets import label, safe_markdown


def _browser() -> QTextBrowser:
    browser = QTextBrowser()
    browser.setOpenExternalLinks(False)
    browser.setOpenLinks(False)
    return browser


class KnowledgeView(BaseView):
    title = "Knowledge Centre"
    subtitle = ("Your research projects, notes and to-do list. Files are on the Documents page; ask about your documents "
                "in Chat.")
    nav_icon = "📚"
    scrollable = False

    def __init__(self, backend, parent=None):
        super().__init__(backend, parent)
        self.tabs = QTabWidget()
        self.tabs.addTab(self._research_tab(), "Research projects")
        self.tabs.addTab(self._notes_tab(), "Notes")
        self.tabs.addTab(self._todo_tab(), "To-do")
        self.body.addWidget(self.tabs, 1)

    # --- Research projects ----------------------------------------------------------

    def _research_tab(self) -> QWidget:
        tab = QWidget()
        layout = QVBoxLayout(tab)
        layout.addWidget(label("Sessions you saved after \"continue my research on …\" in Chat.", "Faint"))
        split = QSplitter()
        self.projects = QListWidget()
        self.projects.currentRowChanged.connect(self._show_project)
        self.project_detail = _browser()
        split.addWidget(self.projects)
        split.addWidget(self.project_detail)
        split.setSizes([260, 600])
        layout.addWidget(split, 1)
        self._project_data = []
        return tab

    def _load_projects(self):
        tool = self.backend.tool("Research")
        if tool is None:
            return
        self.backend.run_io(tool.log.projects, self._projects_loaded,
                            lambda e: self.project_detail.setPlainText(f"Couldn't read the research log: {e}"))

    def _projects_loaded(self, projects):
        self._project_data = projects
        self.projects.clear()
        for project in projects:
            self.projects.addItem(f"{project.name}  ·  {len(project.sessions)} session(s)")
        if not projects:
            self.project_detail.setMarkdown(
                "No research projects yet.\n\nIn **Chat**, try *continue my research on black hole "
                "cosmogenesis* and answer **yes** to save the session."
            )
        else:
            self.projects.setCurrentRow(0)

    def _show_project(self, row: int):
        if not 0 <= row < len(self._project_data):
            return
        project = self._project_data[row]
        lines = [f"## {safe_markdown(project.name)}", f"Started {project.created:%d %b %Y}.", ""]
        for session in reversed(project.sessions):
            lines.append(f"**{session.time:%d %b %Y %H:%M}** — {safe_markdown(session.summary)}")
            for url in session.papers:
                lines.append(f"- {safe_markdown(url)}")
            lines.append("")
        self.project_detail.setMarkdown("\n".join(lines))

    # --- Notes --------------------------------------------------------------------

    def _notes_tab(self) -> QWidget:
        tab = QWidget()
        layout = QVBoxLayout(tab)
        layout.addWidget(label("Things you asked AURORA to remember (\"remember that …\"). "
                               "Edit or delete them in the Memory Centre.", "Faint", wrap=True))
        self.note_search = QLineEdit()
        self.note_search.setPlaceholderText("Filter notes…")
        self.note_search.textChanged.connect(self._fill_notes)
        layout.addWidget(self.note_search)
        self.notes = QListWidget()
        layout.addWidget(self.notes, 1)
        self._note_data = []
        return tab

    def _load_notes(self):
        engine = self.backend.engine
        if engine is None:
            return
        self.backend.run_io(lambda: [f for f in engine.memory.memories() if f.category == "Note"],
                            self._notes_loaded)

    def _notes_loaded(self, notes):
        self._note_data = notes
        self._fill_notes()

    def _fill_notes(self):
        query = self.note_search.text().strip().lower()
        self.notes.clear()
        shown = [n for n in self._note_data if not query or query in n.value.lower()]
        for note in shown:
            created = f"{note.created:%d %b %Y}" if note.created else ""
            self.notes.addItem(f"{note.value}    ·  {created}")
        if not shown:
            self.notes.addItem("No notes yet." if not self._note_data else "No notes match.")

    # --- To-do ----------------------------------------------------------------------

    def _todo_tab(self) -> QWidget:
        tab = QWidget()
        layout = QVBoxLayout(tab)
        layout.addWidget(label("Tick what's done. The same list is on your phone (Home → To-do), and changes "
                               "made there while the PC was away arrive when it connects. In Chat: \"add milk "
                               "to my to-do list\".", "Faint", wrap=True))
        row = QHBoxLayout()
        self.todo_entry = QLineEdit()
        self.todo_entry.setPlaceholderText("Something to do…")
        self.todo_entry.setMaxLength(300)
        self.todo_entry.returnPressed.connect(self._add_todo)
        self.todo_add = QPushButton("Add")
        self.todo_add.clicked.connect(self._add_todo)
        self.todo_delete = QPushButton("Delete")
        self.todo_delete.setObjectName("Danger")
        self.todo_delete.clicked.connect(self._delete_todo)
        row.addWidget(self.todo_entry, 1)
        row.addWidget(self.todo_add)
        row.addWidget(self.todo_delete)
        layout.addLayout(row)
        self.todos = QListWidget()
        self.todos.itemChanged.connect(self._todo_ticked)
        layout.addWidget(self.todos, 1)
        self.todo_status = label("", "Faint", wrap=True)
        layout.addWidget(self.todo_status)
        # Only while the list's file can't be read (Windows can't decrypt it): start over, the old file kept.
        self.todo_restart = QPushButton("Start a new list")
        self.todo_restart.clicked.connect(self._restart_todos)
        self.todo_restart.hide()
        layout.addWidget(self.todo_restart)
        return tab

    def _todo_store(self) -> TodoStore:
        tool = self.backend.tool("To-do")
        return tool.store if tool is not None else TodoStore()

    def _load_todos(self):
        try:
            items = self._todo_store().items()
        except TodoError:
            self._unreadable_todos()
            return
        self._show_todo_controls(True)
        self.todos.blockSignals(True)
        self.todos.clear()
        for item in items:
            row = QListWidgetItem(item["text"])
            row.setFlags(row.flags() | Qt.ItemIsUserCheckable)
            row.setCheckState(Qt.Checked if item["done"] else Qt.Unchecked)
            row.setData(Qt.UserRole, item["uid"])
            font = row.font()
            font.setStrikeOut(item["done"])
            row.setFont(font)
            self.todos.addItem(row)
        self.todos.blockSignals(False)
        left = sum(1 for item in items if not item["done"])
        self.todo_status.setText("Nothing on your to-do list yet." if not items else
                                 f"{left} to do, {len(items) - left} done.")

    def _todo_act(self, action):
        try:
            action()
        except TodoError as error:
            self.todo_status.setText(str(error))
            self._load_todos()                  # an unreadable file shows how to start again
            return
        self._load_todos()

    def _show_todo_controls(self, readable: bool):
        for widget in (self.todo_entry, self.todo_add, self.todo_delete, self.todos):
            widget.setEnabled(readable)
        self.todo_restart.setVisible(not readable)

    def _unreadable_todos(self):
        self.todos.blockSignals(True)
        self.todos.clear()
        self.todos.blockSignals(False)
        self._show_todo_controls(False)
        self.todo_status.setText("Your to-do list can't be read: Windows couldn't open its file (it's encrypted "
                                 "for your Windows account). Your phone keeps its changes until it can. You can "
                                 "start a new list; the old file is kept.")

    def _confirm_restart(self) -> bool:
        answer = QMessageBox.question(
            self, "Start a new to-do list",
            "Start a new, empty to-do list? The old one isn't deleted: its file is kept next to it as "
            "todos.bin.bad, so it can still be opened if Windows can read it again later. Your phone's copy "
            "of the list is added back the next time it connects.")
        return answer == QMessageBox.Yes

    def _restart_todos(self):
        if not self._confirm_restart():
            return
        try:
            moved = self._todo_store().set_aside_unreadable()
        except OSError:
            self.todo_status.setText("The old to-do file couldn't be moved aside. Nothing was changed.")
            return
        self._load_todos()
        if moved is not None and self.todo_restart.isHidden():
            self.todo_status.setText(f"A new to-do list was started. The old file is kept as {moved.name}.")
    def _add_todo(self):
        text = self.todo_entry.text().strip()
        if not text:
            return
        self.todo_entry.clear()
        self._todo_act(lambda: self._todo_store().add(text))

    def _todo_ticked(self, row: QListWidgetItem):
        uid = row.data(Qt.UserRole)
        if uid:
            self._todo_act(lambda: self._todo_store().set_done(uid, row.checkState() == Qt.Checked))

    def _delete_todo(self):
        row = self.todos.currentItem()
        uid = row.data(Qt.UserRole) if row is not None else None
        if uid:
            self._todo_act(lambda: self._todo_store().delete(uid))

    # --- Lifecycle ------------------------------------------------------------------

    def on_engine_ready(self):
        self.on_shown()

    def on_shown(self):
        self._load_todos()                      # the list is on disk: shown even while AURORA starts
        if self.backend.engine is None:
            return
        self._load_projects()
        self._load_notes()
