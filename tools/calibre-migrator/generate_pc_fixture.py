"""Generate a small, synthetic cross-platform fixture using the production importer."""
import shutil
import sys
import tempfile
import zipfile
from pathlib import Path

from pc_catalogue import CATALOGUE, import_books
from pc_importer import import_selection
from test_pc_importer import epub, write_state


def generate(destination):
    destination = Path(destination).resolve()
    destination.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory)
        drive = root / "drive"
        drive.mkdir()
        write_state(drive)
        source = epub(root / "source" / "Libro.epub", "Título PC", "Autor PC", "cross-platform")
        result = import_selection([source], drive)
        if result["copied"] != 1 or result["queued"] != 1 or result["warnings"]:
            raise RuntimeError(f"Fixture producer failed: {result}")
        name = result["packages"][0]
        shutil.copyfile(drive / "Libro.epub", destination / "original.epub")
        shutil.copyfile(drive / "_Sincronizacion" / name, destination / "handoff.zip")
        (destination / "name.txt").write_text(name, encoding="utf-8")
        # ADR-010: the read-only catalogue exactly as the Windows app publishes it.
        library = root / "library"
        library.mkdir()
        other = epub(root / "catalogue-source" / "Catálogo.epub", "Título catálogo", "Autora catálogo", "catalogue")
        report = import_books([other], library, db=root / "state.sqlite")
        if report["copied"] != 1 or report["books"] != 1 or report["warnings"]:
            raise RuntimeError(f"Catalogue producer failed: {report}")
        # Zipped: Android asset packaging renames and inflates *.gz files.
        shutil.rmtree(destination / "catalogue", ignore_errors=True)
        with zipfile.ZipFile(destination / "catalogue.zip", "w") as archive:
            for item in sorted((library / CATALOGUE).iterdir()):
                archive.write(item, item.name)
        shutil.copyfile(library / "Catálogo.epub", destination / "catalogue-original.epub")


if __name__ == "__main__":
    generate(sys.argv[1])
