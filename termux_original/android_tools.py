import subprocess
import json

def ejecutar(comando):
    try:
        r = subprocess.run(
            comando, capture_output=True, text=True, timeout=10
        )
        return r.stdout.strip() or r.stderr.strip() or "Acción ejecutada."
    except Exception as e:
        return f"No se pudo ejecutar: {e}"

def herramienta_android(texto):
    t = texto.lower()

    if "batería" in t or "bateria" in t:
        try:
            d = json.loads(ejecutar(["termux-battery-status"]))
            return f"Jefe, tu batería está al {d['percentage']} por ciento."
        except Exception:
            return "No pude consultar la batería."

    if "abre youtube" in t:
        ejecutar(["am", "start", "-a", "android.intent.action.VIEW",
                  "-d", "https://www.youtube.com"])
        return "Abriendo YouTube, jefe."

    if "abre whatsapp" in t:
        ejecutar(["monkey", "-p", "com.whatsapp", "1"])
        return "Abriendo WhatsApp, jefe."

    return None
