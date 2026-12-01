"""Portable Windows GUI for the BibliotecaAI import protocol (#182)."""
import queue
import sys
import threading
import tkinter as tk
from tkinter import filedialog, messagebox, ttk

from pc_importer import import_selection


class App(tk.Tk):
    def __init__(self):
        super().__init__()
        self.title("BibliotecaAI · Importador de libros")
        self.geometry("760x530")
        self.minsize(620, 480)
        self.paths = []
        self.root_path = tk.StringVar()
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
        ttk.Label(frame,text="Los originales se conservan. Android incorpora los libros al sincronizar. La IA automática se asigna al dispositivo con el estado compartido más reciente; mantenlo conectado. No se modifican notas ni posiciones. Se requiere una versión Android compatible con el importador.",wraplength=690).grid(row=5,column=0,sticky="w",pady=12)
        buttons = ttk.Frame(frame)
        buttons.grid(row=6,column=0,sticky="ew")
        self.go = ttk.Button(buttons,text="Importar libros",command=self.start)
        self.go.pack(side="left")
        self.cancel = ttk.Button(buttons,text="Cancelar",command=self.stop.set,state="disabled")
        self.cancel.pack(side="left",padx=8)
        self.bar = ttk.Progressbar(frame,mode="indeterminate")
        self.bar.grid(row=7,column=0,sticky="ew",pady=(12,8))
        ttk.Label(frame,textvariable=self.status,wraplength=690).grid(row=8,column=0,sticky="w")
        self.controls = [self.files_btn,self.folder_btn,self.remove_btn,self.entry,self.dest_btn,self.go]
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
        self.add([filedialog.askdirectory()])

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

    def start(self):
        if self.busy:
            return
        if not self.paths or not self.root_path.get().strip():
            messagebox.showwarning("Faltan datos","Selecciona libros y la carpeta de la biblioteca.")
            return
        paths, root = tuple(self.paths), self.root_path.get().strip()
        self.busy = True
        self.stop.clear()
        for control in self.controls:
            control.configure(state="disabled")
        self.cancel.configure(state="normal")
        self.bar.start(12)
        def work():
            try:
                result = import_selection(paths,root,lambda msg:self.events.put(("progress",msg)),self.stop.is_set)
                self.events.put(("done",result))
            except Exception as exc:
                self.events.put(("error",str(exc)))
        threading.Thread(target=work,daemon=True).start()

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
                if event == "done":
                    summary = (f"Originales nuevos verificados en el PC: {value['copied']}. "
                               f"Enviados para catalogación: {value['queued']}. "
                               f"Duplicados: {value['duplicate']}. Ya pendientes: {value['pending']}. "
                               f"Bajas históricas omitidas: {value['deleted']}. Avisos: {len(value['warnings'])}.")
                    self.status.set(summary + " Espera a que Drive sincronice y comprueba Biblioteca completa en Android.")
                    details = "\n".join(f"{p}: {m}" for p,m in value["warnings"][:15])
                    messagebox.showinfo("Envío preparado (aceptación Android pendiente)",summary + "\n\n"
                        + "Los archivos se han verificado en el PC. No se acredita la sincronización en Drive hasta que Android procese el envío."
                        + ("\n\n" + details if details else ""))
                else:
                    self.status.set(value)
                    messagebox.showwarning("Importación no completada",value+"\nPuedes reintentar; no se sobrescriben originales existentes.")
        except queue.Empty:
            pass
        self.after(100,self.poll)


if __name__ == "__main__":
    if "--self-test" in sys.argv:
        import io
        import unittest
        import test_pc_importer
        window = App()
        window.withdraw()
        window.update_idletasks()
        window.destroy()
        result = unittest.TextTestRunner(stream=io.StringIO()).run(
            unittest.defaultTestLoader.loadTestsFromModule(test_pc_importer))
        sys.exit(0 if result.wasSuccessful() else 1)
    App().mainloop()
