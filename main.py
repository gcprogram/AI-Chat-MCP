import logging
import sys
from pathlib import Path


def run_script(argv: list[str]) -> None:
    """Die Exe als Python-Ersatz: mcp_servers.json startet Server mit "python servers/x.py", und in der Exe ist sys.executable
    die Exe selbst. Ohne diese Weiche öffnete jeder Serverstart ein neues Programmfenster, das wieder Server startete (ohne Ende)."""
    import runpy
    script = Path(argv[1]).resolve()
    sys.argv = [str(script), *argv[2:]]
    sys.path.insert(0, str(script.parent))  # wie bei "python script.py": Nachbarmodule (mini_mcp) importierbar
    runpy.run_path(str(script), run_name="__main__")


if __name__ == "__main__":
    if getattr(sys, "frozen", False) and len(sys.argv) > 1 and sys.argv[1].lower().endswith(".py"):
        run_script(sys.argv)
        sys.exit(0)
    from chat_app.gui import run
    logging.basicConfig(level=logging.INFO, format="%(asctime)s | %(levelname)s | %(message)s")
    run()
