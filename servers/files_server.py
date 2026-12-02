"""MCP-Server Dateizugriff (stdio) für andere MCP-Clients, z. B. Claude Desktop. Die App selbst nutzt denselben Code im Prozess
(Eintrag "builtin": "files" in mcp_servers.json, siehe chat_app/files_mcp.py). Nur lesen und suchen.

Aufruf: python servers/files_server.py [--root ORDNER | --root Name=ORDNER ...]   (ohne --root: der Benutzerordner)"""
import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from mini_mcp import ToolError as ServeError, serve  # noqa: E402

from chat_app.files_mcp import DEFAULT_ROOTS, FilesServer, ToolError, parse_roots, tool_specs  # noqa: E402


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", action="append", help="Freigegebener Ordner (mehrfach möglich), auch Name=Ordner")
    args = parser.parse_args()
    server = FilesServer(parse_roots(args.root or list(DEFAULT_ROOTS)))

    def wrap(handler):
        def call(arguments):
            try:
                return handler(arguments)
            except ToolError as exc:
                raise ServeError(str(exc)) from None
        return call

    serve("files", tool_specs(), {name: wrap(h) for name, h in server.handlers().items()})


if __name__ == "__main__":
    main()
