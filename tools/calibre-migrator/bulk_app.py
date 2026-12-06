"""Windows desktop candidate for #193: persistent diagnostics and isolated trials."""
import json
import hashlib
import os
from pathlib import Path
import queue
import sys
import threading
import tkinter as tk
from tkinter import filedialog, messagebox, ttk

from bulk_importer import Journal
from bulk_index import detect_index

VERSION = '0.1.0-candidate.4'
LABELS = {'pending':'Pendientes de análisis', 'analysed':'Nuevos analizados',
          'duplicate':'Duplicados en origen', 'existing':'Existentes en vista local',
          'deleted':'Bajas históricas', 'transferring':'Transferencia interrumpida',
          'original_verified':'Original verificado localmente', 'catalogue_pending':'Paquete pendiente',
          'remote_pending':'Confirmación remota pendiente', 'completed':'Completados remotos',
          'retryable_error':'Errores reintentables', 'intervention':'Requieren intervención',
          'rejected':'Rechazados'}


def work_area(window):
    if os.name == 'nt':
        import ctypes
        from ctypes import wintypes
        rect = wintypes.RECT()
        if ctypes.windll.user32.SystemParametersInfoW(48, 0, ctypes.byref(rect), 0):
            return rect.left, rect.top, rect.right, rect.bottom
    return 0, 0, window.winfo_screenwidth(), window.winfo_screenheight()


class App(tk.Tk):
    def __init__(self):
        super().__init__()
        self.title('BibliotecaAI · Importación masiva · ' + VERSION)
        left, top, right, bottom = work_area(self)
        width, height = min(1000, right - left - 40), min(760, bottom - top - 80)
        self.geometry(f'{width}x{height}+{left + 20}+{top + 20}')
        self.minsize(min(820, width), min(600, height))
        self.paths = []
        self.busy = False
        self.stop = threading.Event()
        self.events = queue.Queue(maxsize=64)
        self.destination = tk.StringVar()
        self.journal = tk.StringVar()
        self.index_file = tk.StringVar()
        self.use_index = tk.BooleanVar(value=True)
        self.status = tk.StringVar(value='Abre o crea un diario local para comenzar.')
        self.counter = tk.StringVar(value='Todavía no hay archivos analizados.')
        self.controls = []
        frame = ttk.Frame(self, padding=18)
        frame.pack(fill='both', expand=True)
        ttk.Label(frame, text='Control de importación', font=('Segoe UI', 22, 'bold')).pack(anchor='w')
        ttk.Label(frame, text='Candidato en desarrollo · Análisis de solo lectura y ensayos locales aislados').pack(anchor='w', pady=(3,6))
        self.field(frame, 'Biblioteca de destino (opcional para analizar)', self.destination, self.pick_destination)
        self.field(frame, 'Índice de origen CSV o CSV.GZ (vacío: detección automática)', self.index_file, self.pick_index)
        use_index = ttk.Checkbutton(frame, text='Utilizar índice si está disponible', variable=self.use_index)
        use_index.pack(anchor='w')
        self.controls.append(use_index)
        self.field(frame, 'Diario local (automático si se deja vacío)', self.journal, self.pick_journal)
        source_buttons = ttk.Frame(frame)
        source_buttons.pack(fill='x', pady=(6,3))
        self.button(source_buttons, 'Añadir EPUB…', self.add_files)
        self.button(source_buttons, 'Añadir carpeta…', self.add_folder)
        self.button(source_buttons, 'Quitar selección', self.remove)
        self.listbox = tk.Listbox(frame, height=3, selectmode='extended')
        self.listbox.pack(fill='x')
        actions = ttk.Frame(frame)
        actions.pack(fill='x', pady=6)
        self.button(actions, 'Analizar / reanudar', lambda:self.start('analyse'))
        self.button(actions, 'Simular', lambda:self.start('simulate'))
        self.button(actions, 'Verificar biblioteca', lambda:self.start('audit'))
        self.button(actions, 'Reintentar errores', lambda:self.start('retry'))
        self.pause = ttk.Button(actions, text='Pausar', command=self.stop.set, state='disabled')
        self.pause.pack(side='left', padx=4)
        ttk.Label(frame, textvariable=self.counter, font=('Segoe UI', 11, 'bold')).pack(anchor='w', pady=4)
        self.bar = ttk.Progressbar(frame, mode='determinate', maximum=100)
        self.bar.pack(fill='x', pady=4)
        self.tabs = ttk.Notebook(frame)
        self.summary_text = self.text_tab('Resumen')
        self.limits_text = self.text_tab('Disponibilidad y límites')
        self.issues_text = self.text_tab('Incidencias')
        footer = ttk.Frame(frame)
        self.button(footer, 'Exportar CSV…', self.export)
        self.button(footer, 'Ensayo en carpeta vacía…', self.rehearse)
        self.button(footer, 'Estado de publicación', self.blocked)
        self.status_label = ttk.Label(frame, textvariable=self.status, wraplength=width - 40)
        self.status_label.pack(side='bottom', anchor='w', pady=(8,0))
        footer.pack(side='bottom', fill='x')
        # Reserve footer/status before allocating the resizable notebook. A
        # short screen must shrink the scrolling report, not hide the actions.
        self.tabs.pack(fill='both', expand=True, pady=8)
        self.protocol('WM_DELETE_WINDOW', self.close)
        self.after(100, self.poll)

    def button(self, parent, text, action):
        control = ttk.Button(parent, text=text, command=action)
        control.pack(side='left', padx=(0,5))
        self.controls.append(control)
        return control

    def field(self, parent, label, variable, action):
        ttk.Label(parent, text=label).pack(anchor='w', pady=(5,2))
        row = ttk.Frame(parent)
        row.pack(fill='x')
        entry = ttk.Entry(row, textvariable=variable)
        entry.pack(side='left', fill='x', expand=True, padx=(0,6))
        self.controls.append(entry)
        self.button(row, 'Examinar…', action)

    def text_tab(self, label):
        frame = ttk.Frame(self.tabs)
        self.tabs.add(frame, text=label)
        text = tk.Text(frame, wrap='word', height=10, padx=10, pady=10, state='disabled')
        scroll = ttk.Scrollbar(frame, command=text.yview)
        scroll.pack(side='right', fill='y')
        text.pack(fill='both', expand=True)
        text.configure(yscrollcommand=scroll.set)
        return text

    def pick_journal(self):
        path = filedialog.asksaveasfilename(title='Abrir o crear diario local', defaultextension='.sqlite',
                                          filetypes=[('Diario SQLite', '*.sqlite')], confirmoverwrite=False)
        if path:
            self.journal.set(path)
            if Path(path).exists():
                try:
                    with Journal(path) as journal:
                        self.paths = journal.setting('sources') or []
                        self.listbox.delete(0, 'end')
                        for source in self.paths:
                            self.listbox.insert('end', source)
                        self.destination.set(journal.setting('destination') or '')
                        selected = journal.setting('source_index')
                        self.index_file.set((selected or {}).get('path', ''))
                        self.use_index.set(selected is None or bool(selected.get('path')))
                        self.show_summary(journal.summary(), [])
                except Exception as exc:
                    messagebox.showerror('Diario no disponible', str(exc))

    def pick_index(self):
        path = filedialog.askopenfilename(title='Seleccionar índice bibliográfico de origen',
            filetypes=[('Índice CSV o comprimido', '*.csv *.csv.gz'), ('CSV', '*.csv'), ('CSV.GZ', '*.csv.gz')])
        if path:
            self.index_file.set(path)
            self.use_index.set(True)

    def default_journal(self, sources, destination, selected):
        # The recovery database stays private to this computer, never in Drive.
        key = json.dumps([sorted(str(Path(p).resolve()) for p in sources),
                          str(Path(destination).resolve()) if destination else '', selected],
                         ensure_ascii=False).encode('utf-8')
        root = Path(os.environ.get('LOCALAPPDATA') or Path.home()) / 'BibliotecaAI' / 'Importaciones'
        return str(root / (hashlib.sha256(key).hexdigest() + '.sqlite'))

    def pick_destination(self):
        path = filedialog.askdirectory(title='Biblioteca existente de BibliotecaAI')
        if path:
            self.destination.set(path)

    def add(self, paths):
        for path in paths:
            if path and path not in self.paths:
                self.paths.append(path)
                self.listbox.insert('end', path)

    def add_files(self):
        self.add(filedialog.askopenfilenames(filetypes=[('EPUB', '*.epub')]))

    def add_folder(self):
        self.add([filedialog.askdirectory(title='Carpeta de origen EPUB: se incluirán sus subcarpetas')])

    def remove(self):
        for index in reversed(self.listbox.curselection()):
            self.listbox.delete(index)
            del self.paths[index]

    def progress(self, text):
        try:
            self.events.put_nowait(('progress', text))
        except queue.Full:
            pass

    def start(self, action, output=None):
        if self.busy:
            return
        if not self.paths:
            messagebox.showwarning('Faltan datos', 'Selecciona al menos una carpeta de origen EPUB.')
            return
        sources, destination = tuple(self.paths), self.destination.get()
        selected = self.index_file.get().strip() if self.use_index.get() else None
        journal_path = self.journal.get().strip() or self.default_journal(sources, destination, selected)
        self.journal.set(journal_path)
        self.busy = True
        self.stop.clear()
        self.pause.configure(state='normal')
        for control in self.controls:
            control.configure(state='disabled')
        self.status.set('Procesando. Los recuentos se actualizarán al terminar o pausar.')
        def work():
            try:
                with Journal(journal_path) as journal, journal.exclusive():
                    journal.bind(sources, destination or None)
                    try:
                        chosen = (selected or detect_index(sources)) if selected is not None else ''
                        if action in ('analyse', 'retry', 'simulate', 'rehearse'):
                            journal.prepare_index(chosen, self.stop.is_set, self.progress)
                        elif action == 'export' and chosen:
                            if Path(output).resolve() == Path(chosen).resolve() or Path(str(output) + '.incidencias.csv').resolve() == Path(chosen).resolve():
                                raise ValueError('El informe no puede sustituir el índice de origen')
                        if action in ('analyse', 'retry'):
                            if action == 'retry':
                                journal.retry_errors()
                            journal.discover(self.stop.is_set, self.progress)
                            journal.analyse(self.stop.is_set, self.progress)
                            if destination:
                                journal.refresh_destination(self.stop.is_set, progress=self.progress)
                        elif action == 'audit':
                            if not destination:
                                raise ValueError('Selecciona una biblioteca para auditar')
                            journal.refresh_destination(self.stop.is_set, full_hash=True, progress=self.progress)
                        elif action == 'export':
                            journal.export_csv(output)
                            journal.export_issues(str(output) + '.incidencias.csv')
                        elif action == 'rehearse':
                            journal.rehearse(output, cancelled=self.stop.is_set, progress=self.progress)
                    except InterruptedError:
                        self.progress('Pausa guardada; reanuda con el mismo diario.')
                    issues = [tuple(row) for row in journal.db.execute('SELECT * FROM issues LIMIT 200')]
                    self.events.put(('done', (journal.summary(), issues)))
            except Exception as exc:
                self.events.put(('error', str(exc)))
        threading.Thread(target=work, daemon=True).start()

    def export(self):
        output = filedialog.asksaveasfilename(defaultextension='.csv', filetypes=[('CSV', '*.csv')])
        if output:
            self.start('export', output)

    def rehearse(self):
        if messagebox.askyesno('Ensayo aislado', 'Copia solo datos de prueba a una carpeta nueva y vacía. No selecciona una biblioteca real ni acredita Google Drive. ¿Continuar con un ensayo local?'):
            path = filedialog.askdirectory(title='Carpeta vacía para ensayo local')
            if path:
                self.start('rehearse', path)

    def blocked(self):
        messagebox.showinfo('Publicación de producción pendiente',
            'La importación masiva a la biblioteca está bloqueada en este candidato. Android limita cada estado a 10.000 recibos y 16 MiB; quedan pendientes catálogo incremental, coordinación de escritores y validación Windows/Drive/dos Android. El análisis y los ensayos locales no certifican esos requisitos.')

    def replace_text(self, widget, text):
        widget.configure(state='normal')
        widget.delete('1.0', 'end')
        widget.insert('1.0', text)
        widget.configure(state='disabled')

    def show_summary(self, result, issues):
        states, total = result['states'], result['total']
        done = total - states['pending']
        self.counter.set(f'Detectados: {total:,}  ·  Con estado de análisis: {done:,}  ·  Confirmados remotos: {result["remote_confirmed"]:,}')
        self.bar['value'] = 100 * done / total if total else 0
        rows = [f'{LABELS[key]}: {value:,}' for key,value in states.items()]
        rows += ['', f'Tamaño de EPUB analizados: {result["bytes"]:,} bytes',
                 f'Almacenamiento adicional máximo estimado: {result["additional_bytes_upper_bound"]:,} bytes',
                 f'Metadatos incompletos: {result["incomplete_metadata"]:,}',
                 'Carátulas: ' + json.dumps(result['covers'], ensure_ascii=False)]
        index = result['index']
        if index['selected']:
            rows += ['', f'Registros del índice: {index["rows"]:,}',
                     f'Filas de índice inválidas: {index["invalid"]:,}',
                     f'Libros asociados por SHA y tamaño: {index["matched_books"]:,}',
                     f'Argumentos recuperados del índice: {index["matched_descriptions"]:,}',
                     f'Filas válidas del índice aún sin coincidencia: {index["unmatched_rows"]:,}']
            names = {'matched_path':'Ruta y SHA coincidentes', 'matched_hash':'SHA coincidente (otra ruta)',
                     'not_indexed':'Sin registro de índice', 'hash_mismatch':'Ruta coincide, SHA diferente',
                     'size_mismatch':'Tamaño diferente', 'ambiguous':'Identidad ambigua'}
            rows += [f'{names.get(k,k)}: {v:,}' for k,v in index['states'].items()]
        else:
            rows += ['', 'Sin índice asociado: se utilizan metadatos de los EPUB.']
        measurement = result['analysis_measurement']
        if measurement and measurement['seconds'] > 0:
            rows.append(f'Última sesión: {measurement["files"] / measurement["seconds"]:.1f} EPUB/s · {measurement["seconds"]:.1f} segundos')
        self.replace_text(self.summary_text, '\n'.join(rows))
        self.replace_text(self.limits_text,
            f'Espacio libre del volumen del diario: {result["local_free_bytes"]:,} bytes\n'
            'Cuota remota, conexión a Drive y velocidad de red: no acreditadas.\n'
            'Tiempo de transferencia restante: sin medición remota disponible.\n'
            'Una copia local o un recibo visible localmente no confirma disponibilidad remota.\n\n'
            'Si el origen está en Drive para escritorio, leer los EPUB puede requerir descargarlos. '
            'También puedes analizar una copia local de la misma estructura.\n\n'
            + '\n'.join(result['production_blockers']))
        self.replace_text(self.issues_text, '\n'.join(' · '.join(map(str,row)) for row in issues)
                          or 'Sin incidencias de inventario registradas. Consulta CSV para incidencias por archivo.')

    def poll(self):
        try:
            while True:
                event, value = self.events.get_nowait()
                if event == 'progress':
                    self.status.set(value)
                    continue
                self.busy = False
                self.pause.configure(state='disabled')
                for control in self.controls:
                    control.configure(state='normal')
                if event == 'done':
                    self.show_summary(*value)
                    self.status.set('Diario guardado. Disponibilidad remota pendiente de acreditación.')
                else:
                    self.status.set(value)
                    messagebox.showwarning('Operación no completada', value)
        except queue.Empty:
            pass
        self.after(100, self.poll)

    def close(self):
        if self.busy:
            self.stop.set()
            self.status.set('Pausando de forma segura; cierra cuando termine la operación en curso.')
            return
        self.destroy()


def main():
    if '--crash-worker' in sys.argv:
        _, _, db, target, phase = sys.argv
        with Journal(db) as journal, journal.exclusive():
            journal.rehearse(target, fault=lambda stage, i: os._exit(73) if stage == phase else None)
    elif '--self-test' in sys.argv:
        import tempfile
        import time
        import unittest
        from unittest.mock import patch
        import csv
        from bulk_index import FIELDS
        import test_bulk_importer
        evidence = Path(os.environ.get('BIBLIOTECA_TEST_OUTPUT', os.environ.get('TEMP', '.')))
        evidence.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory() as temp:
            base = Path(temp)
            sources = []
            for index in range(3):
                sources.append(test_bulk_importer.illustrated(base / 'source' / 'Autor' / f'book-{index}.epub', index))
            index_path = base / 'indice.csv'
            with index_path.open('w', encoding='utf-8', newline='') as stream:
                writer = csv.DictWriter(stream, fieldnames=FIELDS)
                writer.writeheader()
                for index, source in enumerate(sources):
                    writer.writerow(dict(libid=str(index), title=f'Índice {index}', authors='Autor',
                        description='Argumento de prueba', labels='Novela & Historia', published='1923',
                        pagecount='120', filename=source.relative_to(base / 'source').as_posix(),
                        sha256sum=hashlib.sha256(source.read_bytes()).hexdigest(), size=source.stat().st_size,
                        serie='', serieseq=''))
            window = App()
            window.journal.set(str(base / 'journal.sqlite'))
            window.add([str(base / 'source')])
            with patch.object(filedialog, 'askopenfilename', return_value=str(index_path)):
                window.pick_index()
            assert window.index_file.get() == str(index_path)
            window.start('analyse')
            deadline = time.monotonic() + 30
            while window.busy and time.monotonic() < deadline:
                window.update()
                time.sleep(0.02)
            assert not window.busy, 'GUI worker did not finish'
            with Journal(base / 'journal.sqlite') as journal:
                assert journal.summary()['states']['analysed'] == 3
                assert journal.summary()['index']['matched_books'] == 3
                assert journal.summary()['index']['matched_descriptions'] == 3
                assert 'Argumentos recuperados del índice: 3' in window.summary_text.get('1.0', 'end')
            window.update()
            left, top, right, bottom = work_area(window)
            for button in [*window.controls, window.status_label]:
                assert button.winfo_ismapped(), 'A control is hidden'
                assert button.winfo_rooty() + button.winfo_height() <= min(bottom, window.winfo_rooty() + window.winfo_height()), 'Control clipped by window or taskbar'
                assert left <= button.winfo_rootx() and button.winfo_rootx() + button.winfo_width() <= right, 'Control clipped horizontally'
            if os.name == 'nt':
                from PIL import ImageGrab
                x, y = window.winfo_rootx(), window.winfo_rooty()
                ImageGrab.grab(bbox=(x, y, x + window.winfo_width(), y + window.winfo_height())).save(evidence / 'BibliotecaAI-bulk-window.png')
            window.destroy()
        path = evidence / 'BibliotecaAI-bulk-self-test.txt'
        with path.open('w', encoding='utf-8') as stream:
            result = unittest.TextTestRunner(stream=stream, verbosity=2).run(
                unittest.defaultTestLoader.loadTestsFromModule(test_bulk_importer))
        sys.exit(0 if result.wasSuccessful() else 1)
    else:
        App().mainloop()


if __name__ == '__main__':
    main()
