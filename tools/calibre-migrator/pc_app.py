"""Portable Windows GUI for the BibliotecaAI import protocol (#182)."""
import queue
import sys
import threading
import tkinter as tk
from tkinter import filedialog, messagebox, ttk

from pc_catalogue import import_books, inspect
from source_index import SourceIndex, detect_index


class App(tk.Tk):
    def __init__(self):
        super().__init__()
        self.title("BibliotecaAI · Importador de libros")
        self.geometry("760x600")
        self.minsize(620, 540)
        self.paths = []
        self.root_path = tk.StringVar()
        self.index_path = tk.StringVar()
        self.status = tk.StringVar(value="Selecciona libros EPUB/MOBI o carpetas.")
        self.stop = threading.Event()
        self.events = queue.Queue()
        self.busy = False
        frame = ttk.Frame(self, padding=18)
        frame.pack(fill="both", expand=True)
        frame.columnconfigure(0, weight=1)
        frame.rowconfigure(2, weight=1)
        ttk.Label(frame, text="Importar a BibliotecaAI", font=("Segoe UI", 18, "bold")).grid(row=0,column=0,sticky="w",pady=(0,12))
        actions = ttk.Frame(frame)
        actions.grid(row=1,column=0,sticky="ew",pady=(0,5))
        self.files_btn = ttk.Button(actions,text="Añadir libros…",command=self.add_files)
        self.folder_btn = ttk.Button(actions,text="Añadir carpeta…",command=self.add_folder)
        self.remove_btn = ttk.Button(actions,text="Quitar selección",command=self.remove)
        for button in (self.files_btn, self.folder_btn, self.remove_btn):
            button.pack(side="left",padx=(0,8))
        listing = ttk.Frame(frame)
        listing.grid(row=2,column=0,sticky="nsew")
        self.listbox = tk.Listbox(listing,selectmode="extended",height=7)
        self.listbox.pack(side="left",fill="both",expand=True)
        scroll = ttk.Scrollbar(listing,orient="vertical",command=self.listbox.yview)
        scroll.pack(side="right",fill="y")
        self.listbox.configure(yscrollcommand=scroll.set)
        ttk.Label(frame,text="Carpeta de BibliotecaAI en Google Drive para ordenadores").grid(row=3,column=0,sticky="w",pady=(12,3))
        dest = ttk.Frame(frame)
        dest.grid(row=4,column=0,sticky="ew")
        dest.columnconfigure(0,weight=1)
        self.entry = ttk.Entry(dest,textvariable=self.root_path)
        self.entry.grid(row=0,column=0,sticky="ew")
        self.dest_btn = ttk.Button(dest,text="Examinar…",command=self.pick_destination)
        self.dest_btn.grid(row=0,column=1,padx=(8,0))
        self.check_btn = ttk.Button(dest,text="Comprobar biblioteca",command=self.check)
        self.check_btn.grid(row=0,column=2,padx=(8,0))
        ttk.Label(frame,text="Índice de metadatos indice.csv (opcional: título, autor, argumento y etiquetas sin IA)").grid(row=5,column=0,sticky="w",pady=(12,3))
        index_row = ttk.Frame(frame)
        index_row.grid(row=6,column=0,sticky="ew")
        index_row.columnconfigure(0,weight=1)
        self.index_entry = ttk.Entry(index_row,textvariable=self.index_path)
        self.index_entry.grid(row=0,column=0,sticky="ew")
        self.index_btn = ttk.Button(index_row,text="Examinar…",command=self.pick_index)
        self.index_btn.grid(row=0,column=1,padx=(8,0))
        self.index_clear = ttk.Button(index_row,text="Sin índice",command=lambda: self.index_path.set(""))
        self.index_clear.grid(row=0,column=2,padx=(8,0))
        ttk.Label(frame,text="Los originales se copian con su nombre a subcarpetas _Libros/NN/MM (Drive solo muestra 200 elementos por carpeta al móvil) y se publica el catálogo en _Catalogo. Cada Android lo lee al abrir la app; las notas, posiciones y clasificaciones quedan en cada dispositivo. Se requiere Biblioteca IA 0.1.301 o superior.",wraplength=690).grid(row=7,column=0,sticky="w",pady=12)
        buttons = ttk.Frame(frame)
        buttons.grid(row=8,column=0,sticky="ew")
        self.go = ttk.Button(buttons,text="Importar libros",command=self.start)
        self.go.pack(side="left")
        self.publish_btn = ttk.Button(buttons,text="Actualizar catálogo",command=self.refresh)
        self.publish_btn.pack(side="left",padx=(8,0))
        self.cancel = ttk.Button(buttons,text="Cancelar",command=self.stop.set,state="disabled")
        self.cancel.pack(side="left",padx=8)
        self.bar = ttk.Progressbar(frame,mode="indeterminate")
        self.bar.grid(row=9,column=0,sticky="ew",pady=(12,8))
        ttk.Label(frame,textvariable=self.status,wraplength=690).grid(row=10,column=0,sticky="w")
        self.controls = [self.files_btn,self.folder_btn,self.remove_btn,self.entry,self.dest_btn,self.check_btn,
                         self.index_entry,self.index_btn,self.index_clear,self.go,self.publish_btn]
        self.protocol("WM_DELETE_WINDOW",self.close)
        self.after(100,self.poll)

    def add(self, paths):
        for path in paths:
            if path and path not in self.paths:
                self.paths.append(path)
                self.listbox.insert("end",path)

    def add_files(self):
        self.add(filedialog.askopenfilenames(filetypes=[("Libros EPUB/MOBI","*.epub *.mobi")]))

    def add_folder(self):
        folder = filedialog.askdirectory()
        self.add([folder])
        if folder and not self.index_path.get().strip():
            try:
                found = detect_index([folder])
            except ValueError as exc:
                found = ""
                self.status.set(str(exc))
            if found:
                self.index_path.set(found)
                self.status.set("Índice de metadatos detectado: " + found)

    def pick_index(self):
        result = filedialog.askopenfilename(filetypes=[("Índice CSV","*.csv *.csv.gz")])
        if result:
            self.index_path.set(result)

    def remove(self):
        for index in reversed(self.listbox.curselection()):
            self.listbox.delete(index)
            del self.paths[index]

    def pick_destination(self):
        result = filedialog.askdirectory()
        if result:
            self.root_path.set(result)

    def close(self):
        if self.busy:
            if messagebox.askyesno("Cancelar","¿Cancelar la importación? Los originales verificados se conservan y pueden recuperarse al reintentar."):
                self.stop.set()
            return
        self.destroy()

    def run(self, task):
        self.busy = True
        self.stop.clear()
        for control in self.controls:
            control.configure(state="disabled")
        self.cancel.configure(state="normal")
        self.bar.start(12)
        def work():
            try:
                self.events.put(task())
            except Exception as exc:
                self.events.put(("error",str(exc)))
        threading.Thread(target=work,daemon=True).start()

    def check(self):
        if self.busy:
            return
        root = self.root_path.get().strip()
        if not root:
            messagebox.showwarning("Faltan datos","Selecciona la carpeta de la biblioteca.")
            return
        self.status.set("Comprobando la biblioteca (solo lectura)…")
        self.run(lambda: ("inspected", inspect(root)))

    def refresh(self):
        if self.busy:
            return
        root = self.root_path.get().strip()
        if not root:
            messagebox.showwarning("Faltan datos","Selecciona la carpeta de la biblioteca.")
            return
        progress = lambda msg: self.events.put(("progress",msg))
        self.run(lambda: ("done", import_books([],root,progress,self.stop.is_set)))

    def start(self):
        if self.busy:
            return
        if not self.paths or not self.root_path.get().strip():
            messagebox.showwarning("Faltan datos","Selecciona libros y la carpeta de la biblioteca.")
            return
        paths, root = tuple(self.paths), self.root_path.get().strip()
        index_path = self.index_path.get().strip()
        progress = lambda msg: self.events.put(("progress",msg))
        def task():
            if not index_path:
                return ("done", import_books(paths,root,progress,self.stop.is_set))
            progress("Leyendo índice de metadatos…")
            with SourceIndex(index_path,self.stop.is_set,progress) as index:
                return ("done", import_books(paths,root,progress,self.stop.is_set,source_index=index))
        self.run(task)

    def poll(self):
        try:
            while True:
                event, value = self.events.get_nowait()
                if event == "progress":
                    self.status.set(value)
                    continue
                self.busy = False
                self.bar.stop()
                for control in self.controls:
                    control.configure(state="normal")
                self.cancel.configure(state="disabled")
                if event == "inspected":
                    summary = inspection_text(value)
                    self.status.set(summary.splitlines()[0])
                    messagebox.showinfo("Biblioteca comprobada (sin cambios)", summary)
                elif event == "done":
                    summary = (f"Originales copiados: {value['copied']}. Libros añadidos al catálogo: {value['added']}. "
                               f"Ya catalogados: {value['duplicate']}. Avisos: {len(value['warnings'])}. "
                               f"Catálogo publicado: {value['books']} libros.")
                    if value.get("index"):
                        found = value["index"]
                        summary += (f" Índice: {found['matched']} con metadatos del CSV, "
                                    f"{found['not_indexed']} no figuran, "
                                    f"{found['size_mismatch'] + found['ambiguous']} con datos discrepantes (se usan los del EPUB).")
                    self.status.set(summary + " Drive subirá los archivos; Android verá los libros al abrir la app.")
                    details = "\n".join(f"{p}: {m}" for p,m in value["warnings"][:15])
                    messagebox.showinfo("Catálogo publicado",summary + "\n\n"
                        + "Los originales y el catálogo se han verificado en el PC. Android los verá cuando Drive termine de subirlos."
                        + ("\n\n" + details if details else ""))
                else:
                    self.status.set(value)
                    messagebox.showwarning("Importación no completada",value+"\nPuedes reintentar; no se sobrescriben originales existentes.")
        except queue.Empty:
            pass
        self.after(100,self.poll)


def inspection_text(info):
    if not info["published"]:
        return ("Todavía no hay catálogo publicado en esta biblioteca.\n"
                "Pulsa «Actualizar catálogo» para crearlo a partir de la biblioteca actual (no se relee ningún libro ya conocido).\n"
                "No se ha descargado, modificado ni escrito nada.")
    return (f"Catálogo publicado: {info['books']} libros en {info['packs']} paquetes y "
            f"{info['covers']} fragmentos de carátulas.\nÚltima versión: {info['published']}\n"
            "No se ha descargado, modificado ni escrito nada.")


if __name__ == "__main__":
    if "--self-test" in sys.argv:
        import io
        import unittest
        import test_pc_catalogue
        import test_pc_importer
        window = App()
        window.withdraw()
        window.update_idletasks()
        window.destroy()
        result = unittest.TextTestRunner(stream=io.StringIO()).run(
            unittest.TestSuite([unittest.defaultTestLoader.loadTestsFromModule(test_pc_importer),
                                unittest.defaultTestLoader.loadTestsFromModule(test_pc_catalogue)]))
        sys.exit(0 if result.wasSuccessful() else 1)
    App().mainloop()
