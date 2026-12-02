"""Small Windows GUI. No credentials, no network, no modification of source."""
import tkinter as tk
from tkinter import ttk, filedialog, messagebox
from pathlib import Path
import queue
import threading
import os
import sys
from migrator import scan, migrate, choose_files, summarize_report, _Image


class App(tk.Tk):
    def __init__(self):
        super().__init__()
        self.title("BibliotecaAI · Importador masivo EPUB — v3")
        self.geometry("740x470")
        self.minsize(600, 380)
        self.source = tk.StringVar()
        self.output = tk.StringVar()
        self.all_formats = tk.BooleanVar(value=True)
        self.status = tk.StringVar(value="Selecciona una carpeta que contenga tus EPUB o una biblioteca Calibre.")
        self.events = queue.Queue()
        self.stop = threading.Event()
        self.busy = False
        panel = ttk.Frame(self, padding=20)
        panel.pack(fill="both", expand=True)
        panel.columnconfigure(0, weight=1)
        ttk.Label(panel, text="Importador masivo EPUB · v3", font=("Segoe UI", 17, "bold")).grid(row=0, column=0, columnspan=2, sticky="w", pady=(0, 16))
        for row, label, var in [(1, "Carpeta de EPUB o biblioteca Calibre de origen", self.source), (3, "Carpeta temporal de intercambio (fuera de la biblioteca activa)", self.output)]:
            ttk.Label(panel, text=label).grid(row=row,column=0,columnspan=2,sticky="w")
            ttk.Entry(panel,textvariable=var).grid(row=row+1,column=0,sticky="ew",pady=(3,12))
            ttk.Button(panel,text="Examinar…",command=lambda v=var:self.pick(v)).grid(row=row+1,column=1,padx=(8,0),pady=(3,12))
        ttk.Checkbutton(panel,text="Conservar todos los formatos compatibles (si no: EPUB > MOBI)",variable=self.all_formats).grid(row=5,column=0,columnspan=2,sticky="w")
        ttk.Label(panel,text="1. Selecciona la carpeta de EPUB y analiza. 2. Genera los ZIP con títulos, autores y miniaturas verificadas.\n3. En BibliotecaAI Android, Ajustes → Importar biblioteca de Calibre, selecciona cada ZIP. No copies los ZIP a _Sincronizacion.",wraplength=620).grid(row=6,column=0,columnspan=2,sticky="w",pady=12)
        buttons=ttk.Frame(panel)
        buttons.grid(row=7,column=0,columnspan=2,sticky="w")
        self.preview=ttk.Button(buttons,text="Analizar",command=lambda:self.start(False)); self.preview.pack(side="left")
        self.go=ttk.Button(buttons,text="Preparar para BibliotecaAI",command=lambda:self.start(True)); self.go.pack(side="left",padx=8)
        self.cancel=ttk.Button(buttons,text="Cancelar",command=self.stop.set,state="disabled"); self.cancel.pack(side="left")
        self.bar=ttk.Progressbar(panel,mode="indeterminate")
        self.bar.grid(row=8,column=0,columnspan=2,sticky="ew",pady=14)
        ttk.Label(panel,textvariable=self.status,wraplength=620).grid(row=9,column=0,columnspan=2,sticky="w")
        self.protocol("WM_DELETE_WINDOW",self.close)
        self.after(100,self.poll)

    def pick(self,var):
        if self.busy: return
        path=filedialog.askdirectory()
        if path: var.set(path)

    def close(self):
        if self.busy:
            if messagebox.askyesno("Cancelar", "¿Cancelar la operación? Los ZIP ya verificados se conservan."):
                self.stop.set()
            return
        self.destroy()

    def start(self, create):
        source, output, all_formats=self.source.get().strip(),self.output.get().strip(),self.all_formats.get()
        if not source or (create and not output):
            messagebox.showwarning("Faltan carpetas","Selecciona origen y destino.")
            return
        if self.busy: return
        self.busy=True; self.stop.clear()
        self.preview.configure(state="disabled"); self.go.configure(state="disabled"); self.cancel.configure(state="normal")
        self.bar.start(15)
        def job():
            try:
                if create:
                    run,count,books=migrate(source,output,all_formats,lambda msg:self.events.put(("status",msg)),self.stop.is_set)
                    self.events.put(("done",(run,count,books,summarize_report(run))))
                else:
                    records,warnings=scan(source)
                    count=sum(len(choose_files(r,all_formats)) for r in records)
                    metas = [r.meta_for(p) for r in records for p in choose_files(r, all_formats)]
                    missing = sum(not m.authors for m in metas)
                    name = sum(m.source == "nombre" for m in metas)
                    covers = sum(m.cover is not None for m in metas)
                    self.events.put(("preview",f"{count} archivos; {count-name} títulos por metadatos; {name} por nombre; {missing} sin autor; {covers} portadas localizadas; {len(warnings)} avisos. Consulta Informe.csv tras preparar."))
            except Exception as exc:
                self.events.put(("error",str(exc)))
        threading.Thread(target=job,daemon=True).start()

    def poll(self):
        try:
            while True:
                kind,value=self.events.get_nowait()
                if kind=="status":
                    self.status.set(value); continue
                self.busy=False; self.bar.stop()
                self.preview.configure(state="normal"); self.go.configure(state="normal"); self.cancel.configure(state="disabled")
                if kind=="done":
                    run,count,books,summary=value
                    result = (f"{books} originales preparados en {count} ZIP; {summary['duplicate']} duplicados; {summary['error']} errores; {summary['unsupported']} fichas sin formato; {summary['warning']} avisos. "
                              f"Metadatos por catálogo: {summary['metadata_catalog']}; por OPF externo: {summary['metadata_opf']}; internos del archivo: {summary['metadata_internal']}; por nombre: {summary['metadata_name']}. "
                              f"Portadas incluidas y verificadas: {summary['covers']}; localizadas sin miniatura válida: {summary['pending_covers']}; sin portada localizada: {books-summary['covers']-summary['pending_covers']}; argumentos: {summary['synopses']}.")
                    self.status.set(result + " Consulta Informe.csv. Falta incorporarlos desde Android.")
                    if messagebox.askyesno("Paquetes preparados (no importados aún)", result + "\nEn Android, usa Ajustes → Importar biblioteca de Calibre.\n¿Abrir carpeta de salida?"):
                        os.startfile(str(run))
                elif kind=="error":
                    self.status.set(value); messagebox.showwarning("Operación no completada",value+"\nConsulta la carpeta de destino si hay paquetes anteriores.")
                else:
                    self.status.set(value)
        except queue.Empty:
            pass
        self.after(100,self.poll)


if __name__=="__main__":
    if _Image is None and (getattr(sys, "frozen", False) or "--self-test" in sys.argv):
        if "--self-test" not in sys.argv:
            messagebox.showerror("Importador incompleto", "Falta el decodificador de imágenes. Instala el ejecutable oficial completo.")
        sys.exit(2)
    if "--self-test" in sys.argv:
        import io
        import unittest
        import test_migrator
        window = App()
        window.withdraw()
        window.update_idletasks()
        window.destroy()
        suite = unittest.defaultTestLoader.loadTestsFromModule(test_migrator)
        result = unittest.TextTestRunner(stream=io.StringIO()).run(suite)
        sys.exit(0 if result.wasSuccessful() else 1)
    App().mainloop()
