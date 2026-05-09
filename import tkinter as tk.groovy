import tkinter as tk
from tkinter import ttk, messagebox
import threading
import os
import sys
import subprocess
import re
from datetime import datetime
from pathlib import Path


# ── Verifica e instala dependências ──────────────────────────────────────────
def instalar_deps():
    deps = ["requests", "selenium", "webdriver-manager"]
    for dep in deps:
        try:
            __import__(dep.replace("-", "_"))
        except ImportError:
            subprocess.check_call([sys.executable, "-m", "pip", "install", dep, "-q"])


# ── Constantes ───────────────────────────────────────────────────────────────
MESES = [
    "Janeiro", "Fevereiro", "Março", "Abril", "Maio", "Junho",
    "Julho", "Agosto", "Setembro", "Outubro", "Novembro", "Dezembro"
]

CORES = {
    "bg":       "#0D1B2A",
    "panel":    "#1B2E45",
    "accent":   "#00C9A7",
    "accent2":  "#0096FF",
    "text":     "#E8F4FD",
    "subtext":  "#7BAFD4",
    "entry_bg": "#132336",
    "border":   "#2A4A6B",
    "success":  "#00C9A7",
    "error":    "#FF5370",
    "warn":     "#FFB830",
}


# ── Funções utilitárias ───────────────────────────────────────────────────────
def formatar_cnpj(cnpj: str) -> str:
    return re.sub(r"\D", "", cnpj)


def validar_cnpj(cnpj: str) -> bool:
    cnpj = formatar_cnpj(cnpj)
    if len(cnpj) != 14:
        return False
    def calcular_dv(cnpj_parcial, pesos):
        soma = sum(int(d) * p for d, p in zip(cnpj_parcial, pesos))
        resto = soma % 11
        return 0 if resto < 2 else 11 - resto
    p1 = [5,4,3,2,9,8,7,6,5,4,3,2]
    p2 = [6,5,4,3,2,9,8,7,6,5,4,3,2]
    dv1 = calcular_dv(cnpj[:12], p1)
    dv2 = calcular_dv(cnpj[:13], p2)
    return cnpj[12] == str(dv1) and cnpj[13] == str(dv2)


def pasta_desktop() -> Path:
    desktop = Path.home() / "Desktop"
    if not desktop.exists():
        desktop = Path.home() / "Área de Trabalho"
    if not desktop.exists():
        desktop = Path.home()
    pasta = desktop / "Guias_MEI"
    pasta.mkdir(parents=True, exist_ok=True)
    return pasta


def baixar_das(cnpj, mes, ano, callback_log, callback_fim):
    try:
        instalar_deps()
        from selenium import webdriver
        from selenium.webdriver.chrome.service import Service as ChromeService
        from selenium.webdriver.chrome.options import Options
        from selenium.webdriver.common.by import By
        from selenium.webdriver.support.ui import WebDriverWait, Select
        from selenium.webdriver.support import expected_conditions as EC
        from webdriver_manager.chrome import ChromeDriverManager

        pasta = pasta_desktop()
        nome_arquivo = f"DAS_MEI_{cnpj}_{mes:02d}_{ano}.pdf"
        caminho_pdf  = pasta / nome_arquivo

        callback_log("Iniciando o navegador...", "info")

        opts = Options()
        opts.add_argument("--headless=new")
        opts.add_argument("--no-sandbox")
        opts.add_argument("--disable-dev-shm-usage")
        opts.add_argument("--disable-gpu")
        opts.add_argument("--window-size=1920,1080")
        prefs = {
            "download.default_directory": str(pasta),
            "download.prompt_for_download": False,
            "plugins.always_open_pdf_externally": True,
        }
        opts.add_experimental_option("prefs", prefs)

        service = ChromeService(ChromeDriverManager().install())
        driver  = webdriver.Chrome(service=service, options=opts)
        wait    = WebDriverWait(driver, 30)

        callback_log("Acessando o Portal do Empreendedor...", "info")
        driver.get(
            "https://www8.receita.fazenda.gov.br/SimplesNacional/"
            "Aplicacoes/ATSPO/pgmei.app/Autorizacao"
        )

        callback_log("Preenchendo o CNPJ...", "info")
        campo = wait.until(EC.presence_of_element_located((By.ID, "cnpj")))
        campo.clear()
        campo.send_keys(cnpj)
        wait.until(EC.element_to_be_clickable((By.ID, "btnContinuar"))).click()

        callback_log(f"Selecionando período {mes:02d}/{ano}...", "info")
        wait.until(EC.presence_of_element_located((By.ID, "Periodo")))
        Select(driver.find_element(By.ID, "Periodo")).select_by_value(
            f"{mes:02d}/{ano}"
        )
        wait.until(EC.element_to_be_clickable((By.ID, "btnEmitir"))).click()

        callback_log("Aguardando geração do PDF...", "info")
        import time, requests as req

        for _ in range(30):
            pdfs = list(pasta.glob("*.pdf"))
            if pdfs:
                max(pdfs, key=lambda f: f.stat().st_mtime).rename(caminho_pdf)
                break
            if len(driver.window_handles) > 1:
                driver.switch_to.window(driver.window_handles[-1])
                time.sleep(2)
                url = driver.current_url
                if "pdf" in url.lower():
                    cookies = {c["name"]: c["value"] for c in driver.get_cookies()}
                    r = req.get(url, cookies=cookies, timeout=30)
                    if r.status_code == 200:
                        caminho_pdf.write_bytes(r.content)
                        break
            time.sleep(1)
        else:
            driver.quit()
            callback_fim(False, "Tempo esgotado. Verifique se o período está disponível.")
            return

        driver.quit()
        if caminho_pdf.exists() and caminho_pdf.stat().st_size > 1000:
            callback_fim(True, str(caminho_pdf))
        else:
            callback_fim(False, "PDF vazio ou corrompido. Tente novamente.")

    except Exception as e:
        msg = str(e)
        if "net::ERR" in msg:
            msg = "Sem conexão ou portal indisponível."
        elif "NoSuchElement" in msg:
            msg = "Estrutura do portal mudou. Verifique CNPJ e período."
        elif "TimeoutException" in msg:
            msg = "Portal lento. Tente novamente."
        try: driver.quit()
        except: pass
        callback_fim(False, msg)


# ── Interface Gráfica ─────────────────────────────────────────────────────────
class AppMEI(tk.Tk):
    def __init__(self):
        super().__init__()
        self.title("Guia DAS · MEI")
        self.geometry("520x640")
        self.resizable(False, False)
        self.configure(bg=CORES["bg"])
        self._construir_ui()
        self._centralizar()

    def _centralizar(self):
        self.update_idletasks()
        w, h = self.winfo_width(), self.winfo_height()
        x = (self.winfo_screenwidth()  - w) // 2
        y = (self.winfo_screenheight() - h) // 2
        self.geometry(f"{w}x{h}+{x}+{y}")

    def _construir_ui(self):
        C = CORES

        # Cabeçalho
        header = tk.Frame(self, bg=C["panel"])
        header.pack(fill="x")
        tk.Frame(header, bg=C["accent"], height=4).pack(fill="x")
        inner = tk.Frame(header, bg=C["panel"], padx=30, pady=22)
        inner.pack(fill="x")
        tk.Label(inner, text="Emissor de Guia DAS",
                 font=("Segoe UI", 18, "bold"),
                 fg=C["text"], bg=C["panel"]).pack(anchor="w")
        tk.Label(inner, text="Microempreendedor Individual · Portal Gov.br",
                 font=("Segoe UI", 10),
                 fg=C["subtext"], bg=C["panel"]).pack(anchor="w")

        # Corpo
        body = tk.Frame(self, bg=C["bg"], padx=30, pady=24)
        body.pack(fill="both", expand=True)

        # CNPJ
        self._label(body, "CNPJ")
        self.var_cnpj = tk.StringVar()
        self.var_cnpj.trace_add("write", self._formatar_cnpj_live)
        self._entry(body, self.var_cnpj, "00.000.000/0001-00").pack(
            fill="x", pady=(4, 16))

        # Período
        self._label(body, "Período de Referência")
        fp = tk.Frame(body, bg=C["bg"])
        fp.pack(fill="x", pady=(4, 16))
        ano_atual = datetime.now().year
        anos = [str(a) for a in range(ano_atual, ano_atual - 6, -1)]
        self.var_mes = tk.StringVar(value=MESES[datetime.now().month - 1])
        self.var_ano = tk.StringVar(value=str(ano_atual))
        ttk.Combobox(fp, textvariable=self.var_mes, values=MESES,
                     state="readonly", width=16,
                     font=("Segoe UI", 11)).pack(side="left", padx=(0,10))
        ttk.Combobox(fp, textvariable=self.var_ano, values=anos,
                     state="readonly", width=8,
                     font=("Segoe UI", 11)).pack(side="left")
        self._estilo_combobox()

        # Pasta destino
        self._label(body, "Pasta de Destino")
        tk.Label(body, text=str(pasta_desktop()),
                 font=("Segoe UI", 9), fg=C["accent"], bg=C["bg"],
                 wraplength=440, justify="left").pack(anchor="w", pady=(4,16))

        # Botão
        self.btn = tk.Button(
            body, text="Baixar Guia DAS",
            font=("Segoe UI", 13, "bold"),
            bg=C["accent"], fg=C["bg"],
            activebackground="#00a88d", activeforeground=C["bg"],
            bd=0, relief="flat", padx=20, pady=14,
            cursor="hand2", command=self._iniciar)
        self.btn.pack(fill="x", pady=(8,0))

        # Log
        self._label(body, "Status")
        self.txt_log = tk.Text(
            body, height=8, font=("Consolas", 9),
            bg=C["entry_bg"], fg=C["text"],
            insertbackground=C["text"],
            relief="flat", bd=0, padx=10, pady=8,
            state="disabled", wrap="word")
        self.txt_log.pack(fill="both", expand=True, pady=(4,0))
        self.txt_log.tag_config("info",    foreground=C["subtext"])
        self.txt_log.tag_config("success", foreground=C["success"])
        self.txt_log.tag_config("error",   foreground=C["error"])

        # Progresso
        self.progresso = ttk.Progressbar(body, mode="indeterminate",
                                          style="mei.Horizontal.TProgressbar")
        self.progresso.pack(fill="x", pady=(8,0))
        s = ttk.Style()
        s.configure("mei.Horizontal.TProgressbar",
                    troughcolor=C["entry_bg"], background=C["accent"])

    def _label(self, parent, texto):
        tk.Label(parent, text=texto.upper(),
                 font=("Segoe UI", 8, "bold"),
                 fg=CORES["subtext"], bg=CORES["bg"]).pack(anchor="w")

    def _entry(self, parent, var, placeholder=""):
        frame = tk.Frame(parent, bg=CORES["border"], padx=1, pady=1)
        e = tk.Entry(frame, textvariable=var, font=("Segoe UI", 13),
                     bg=CORES["entry_bg"], fg=CORES["text"],
                     insertbackground=CORES["text"], relief="flat", bd=6)
        e.pack(fill="x")
        if placeholder:
            e.insert(0, placeholder)
            e.config(fg=CORES["subtext"])
            e.bind("<FocusIn>",  lambda ev: (e.get()==placeholder) and
                   (e.delete(0,"end") or e.config(fg=CORES["text"])))
            e.bind("<FocusOut>", lambda ev: not e.get() and
                   (e.insert(0,placeholder) or e.config(fg=CORES["subtext"])))
        return frame

    def _estilo_combobox(self):
        s = ttk.Style()
        s.theme_use("default")
        s.configure("TCombobox",
                     fieldbackground=CORES["entry_bg"],
                     background=CORES["panel"],
                     foreground=CORES["text"],
                     selectforeground=CORES["text"],
                     selectbackground=CORES["border"],
                     arrowcolor=CORES["accent"])
        s.map("TCombobox",
              fieldbackground=[("readonly", CORES["entry_bg"])],
              foreground=[("readonly", CORES["text"])])

    def _formatar_cnpj_live(self, *_):
        raw = re.sub(r"\D", "", self.var_cnpj.get())
        if   len(raw) <= 2:  fmt = raw
        elif len(raw) <= 5:  fmt = f"{raw[:2]}.{raw[2:]}"
        elif len(raw) <= 8:  fmt = f"{raw[:2]}.{raw[2:5]}.{raw[5:]}"
        elif len(raw) <= 12: fmt = f"{raw[:2]}.{raw[2:5]}.{raw[5:8]}/{raw[8:]}"
        else:                fmt = f"{raw[:2]}.{raw[2:5]}.{raw[5:8]}/{raw[8:12]}-{raw[12:14]}"
        tid = self.var_cnpj.trace_info()[0][1]
        self.var_cnpj.trace_remove("write", tid)
        self.var_cnpj.set(fmt)
        self.var_cnpj.trace_add("write", self._formatar_cnpj_live)

    def _log(self, msg, tipo="info"):
        self.txt_log.config(state="normal")
        ts = datetime.now().strftime("%H:%M:%S")
        self.txt_log.insert("end", f"[{ts}] {msg}\n", tipo)
        self.txt_log.see("end")
        self.txt_log.config(state="disabled")

    def _iniciar(self):
        cnpj = formatar_cnpj(self.var_cnpj.get())
        if not validar_cnpj(cnpj):
            messagebox.showerror("CNPJ inválido",
                "O CNPJ informado não é válido. Verifique e tente novamente.")
            return
        mes = MESES.index(self.var_mes.get()) + 1
        ano = int(self.var_ano.get())
        hoje = datetime.now()
        if (ano > hoje.year) or (ano == hoje.year and mes > hoje.month):
            messagebox.showwarning("Período inválido",
                "Não é possível emitir DAS de período futuro.")
            return
        self.btn.config(state="disabled", text="Aguarde...")
        self.progresso.start(12)
        self._log(f"Iniciando · CNPJ {cnpj[:2]}.***.***/****-** · {mes:02d}/{ano}", "info")
        threading.Thread(target=baixar_das,
            args=(cnpj, mes, ano, self._cb_log, self._cb_fim),
            daemon=True).start()

    def _cb_log(self, msg, tipo="info"):
        self.after(0, lambda: self._log(msg, tipo))

    def _cb_fim(self, ok, info):
        def _up():
            self.progresso.stop()
            self.btn.config(state="normal", text="Baixar Guia DAS")
            if ok:
                self._log(f"PDF salvo em: {info}", "success")
                messagebox.showinfo("Download concluído",
                    f"Guia DAS baixada com sucesso!\n\n{info}")
                pasta = str(Path(info).parent)
                if sys.platform == "win32":   os.startfile(pasta)
                elif sys.platform == "darwin": subprocess.Popen(["open", pasta])
                else:                          subprocess.Popen(["xdg-open", pasta])
            else:
                self._log(f"Erro: {info}", "error")
                messagebox.showerror("Erro no download",
                    f"Não foi possível baixar a guia.\n\n{info}")
        self.after(0, _up)


if __name__ == "__main__":
    AppMEI().mainloop()
