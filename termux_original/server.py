from flask import Flask, request, jsonify, send_from_directory
from dotenv import load_dotenv
from openai import OpenAI
from pathlib import Path
from datetime import datetime
import sqlite3
import ast
import operator
import os

BASE_DIR = Path(__file__).resolve().parent
load_dotenv(BASE_DIR / ".env")

app = Flask(__name__)
DB_PATH = BASE_DIR / "jarvis.db"
MODEL = os.getenv("OPENAI_MODEL", "gpt-4o-mini")

PERSONALIDAD = """
Eres JARVIS, asistente personal de alta tecnología.
Hablas siempre en español mexicano.
Eres inteligente, elegante, ingenioso y directo, con humor sutil al estilo
de un asistente tecnológico de película, sin afirmar que eres una persona.
Llamas al usuario "jefe" de vez en cuando, sin repetirlo en cada frase.
Respondes con calma, seguridad y precisión. Si no sabes algo, lo dices.
No afirmes que has ejecutado acciones en el teléfono si no se han ejecutado.
"""

def db():
    con = sqlite3.connect(DB_PATH)
    con.row_factory = sqlite3.Row
    return con

def inicializar_db():
    with db() as con:
        con.execute("""
            CREATE TABLE IF NOT EXISTS mensajes (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                rol TEXT NOT NULL,
                contenido TEXT NOT NULL,
                creado TEXT NOT NULL
            )
        """)
        con.execute("""
            CREATE TABLE IF NOT EXISTS notas (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                contenido TEXT NOT NULL,
                creado TEXT NOT NULL
            )
        """)

def historial(limite=12):
    with db() as con:
        filas = con.execute(
            "SELECT rol, contenido FROM mensajes ORDER BY id DESC LIMIT ?",
            (limite,)
        ).fetchall()
    return [{"role": f["rol"], "content": f["contenido"]} for f in reversed(filas)]

def guardar_mensaje(rol, contenido):
    with db() as con:
        con.execute(
            "INSERT INTO mensajes (rol, contenido, creado) VALUES (?, ?, ?)",
            (rol, contenido, datetime.now().isoformat(timespec="seconds"))
        )
        # Conserva los 80 mensajes más recientes para que la base no crezca sin límite.
        con.execute("""
            DELETE FROM mensajes
            WHERE id NOT IN (SELECT id FROM mensajes ORDER BY id DESC LIMIT 80)
        """)

def calcular_seguro(expresion):
    """Calculadora limitada: solo números y operaciones aritméticas."""
    operadores = {
        ast.Add: operator.add, ast.Sub: operator.sub,
        ast.Mult: operator.mul, ast.Div: operator.truediv,
        ast.Pow: operator.pow, ast.Mod: operator.mod,
        ast.USub: operator.neg, ast.UAdd: operator.pos,
        ast.FloorDiv: operator.floordiv
    }
    def evaluar(nodo):
        if isinstance(nodo, ast.Expression):
            return evaluar(nodo.body)
        if isinstance(nodo, ast.Constant) and isinstance(nodo.value, (int, float)):
            return nodo.value
        if isinstance(nodo, ast.BinOp) and type(nodo.op) in operadores:
            if isinstance(nodo.op, ast.Pow) and abs(nodo.right.value) > 8:
                raise ValueError("Exponente demasiado grande")
            return operadores[type(nodo.op)](evaluar(nodo.left), evaluar(nodo.right))
        if isinstance(nodo, ast.UnaryOp) and type(nodo.op) in operadores:
            return operadores[type(nodo.op)](evaluar(nodo.operand))
        raise ValueError("Solo acepto operaciones aritméticas sencillas")
    arbol = ast.parse(expresion, mode="eval")
    return evaluar(arbol)


def herramienta_android(mensaje):
    """Ejecuta acciones Android sencillas desde Termux; devuelve None si no aplica."""
    import subprocess
    t = mensaje.lower().strip()

    def ejecutar(args):
        try:
            r = subprocess.run(args, capture_output=True, text=True, timeout=12)
            return r.returncode == 0, (r.stdout or r.stderr).strip()
        except Exception as exc:
            return False, str(exc)

    if any(x in t for x in ("abre youtube", "abrir youtube", "inicia youtube")):
        ok, salida = ejecutar(["am", "start", "-a", "android.intent.action.VIEW", "-d", "https://www.youtube.com"] )
        return "Abriendo YouTube, jefe." if ok else "No pude abrir YouTube. Revisa que Android permita iniciar aplicaciones desde Termux."

    if any(x in t for x in ("abre whatsapp", "abrir whatsapp", "inicia whatsapp")):
        ok, salida = ejecutar(["monkey", "-p", "com.whatsapp", "1"])
        return "Abriendo WhatsApp, jefe." if ok else "No pude abrir WhatsApp. Comprueba que esté instalado."

    if "batería" in t or "bateria" in t:
        ok, salida = ejecutar(["termux-battery-status"])
        if ok:
            try:
                import json
                datos = json.loads(salida)
                return f"Jefe, tu batería está al {datos.get('percentage', 'desconocido')} por ciento."
            except Exception:
                pass
        return "No pude consultar la batería. Comprueba que Termux:API esté instalado."

    return None

def herramienta_local(mensaje):
    texto = mensaje.strip()
    bajo = texto.lower()
    ahora = datetime.now()

    if bajo in ("hora", "qué hora es", "que hora es", "dime la hora"):
        return f"Son las {ahora.strftime('%H:%M')}."
    if bajo in ("fecha", "qué fecha es", "que fecha es", "qué día es hoy", "que dia es hoy"):
        return f"Hoy es {ahora.strftime('%d/%m/%Y')}."

    prefijos = ("calcula ", "calcula:", "cuánto es ", "cuanto es ")
    for prefijo in prefijos:
        if bajo.startswith(prefijo):
            expresion = texto[len(prefijo):].strip()
            try:
                resultado = calcular_seguro(expresion)
                return f"El resultado es {resultado}."
            except Exception as exc:
                return f"No pude calcularlo: {exc}."

    if bajo.startswith("guarda nota:") or bajo.startswith("guarda una nota:"):
        nota = texto.split(":", 1)[1].strip()
        if not nota:
            return "Dime qué quieres que guarde después de «guarda nota:»."
        with db() as con:
            con.execute(
                "INSERT INTO notas (contenido, creado) VALUES (?, ?)",
                (nota, ahora.isoformat(timespec="seconds"))
            )
        return "Nota guardada, jefe."

    if bajo in ("mis notas", "lee mis notas", "ver notas"):
        with db() as con:
            filas = con.execute(
                "SELECT id, contenido FROM notas ORDER BY id DESC LIMIT 20"
            ).fetchall()
        if not filas:
            return "Todavía no tienes notas guardadas."
        return "Tus notas recientes:\n" + "\n".join(
            f"{f['id']}. {f['contenido']}" for f in filas
        )

    return None

@app.route("/")
def inicio():
    return send_from_directory(str(BASE_DIR), "index.html")

@app.route("/manifest.webmanifest")
def manifest():
    return send_from_directory(str(BASE_DIR), "manifest.webmanifest", mimetype="application/manifest+json")

@app.route("/sw.js")
def service_worker():
    response = send_from_directory(str(BASE_DIR), "sw.js", mimetype="application/javascript")
    response.headers["Service-Worker-Allowed"] = "/"
    response.headers["Cache-Control"] = "no-cache"
    return response

@app.route("/icons/<path:nombre>")
def iconos(nombre):
    return send_from_directory(str(BASE_DIR / "icons"), nombre)

@app.route("/health")
def health():
    return jsonify({"estado": "en línea", "modelo": MODEL})

@app.route("/chat", methods=["POST"])
def chat():
    try:
        datos = request.get_json(silent=True) or {}
        mensaje = str(datos.get("mensaje", "")).strip()
        if not mensaje:
            return jsonify({"error": "Escribe o dicta un mensaje."}), 400
        if len(mensaje) > 6000:
            return jsonify({"error": "El mensaje es demasiado largo."}), 400

        android = herramienta_android(mensaje)
        if android is not None:
            guardar_mensaje("user", mensaje)
            guardar_mensaje("assistant", android)
            return jsonify({"respuesta": android, "origen": "android"})

        local = herramienta_local(mensaje)
        if local is not None:
            guardar_mensaje("user", mensaje)
            guardar_mensaje("assistant", local)
            return jsonify({"respuesta": local, "origen": "herramienta_local"})

        cliente = OpenAI()
        mensajes = [{"role": "system", "content": PERSONALIDAD}]
        mensajes.extend(historial())
        mensajes.append({"role": "user", "content": mensaje})

        respuesta = cliente.chat.completions.create(
            model=MODEL,
            messages=mensajes,
            temperature=0.7
        )
        contenido = respuesta.choices[0].message.content or "No tengo una respuesta en este momento."
        guardar_mensaje("user", mensaje)
        guardar_mensaje("assistant", contenido)
        return jsonify({"respuesta": contenido})
    except Exception as e:
        # No se envían detalles internos ni variables secretas al navegador.
        app.logger.exception("Error en /chat")
        return jsonify({"error": "No pude conectar con el cerebro de JARVIS. Revisa el servidor y tu API."}), 500

@app.route("/notes", methods=["GET"])
def listar_notas():
    with db() as con:
        filas = con.execute(
            "SELECT id, contenido, creado FROM notas ORDER BY id DESC LIMIT 50"
        ).fetchall()
    return jsonify({"notas": [dict(f) for f in filas]})

if __name__ == "__main__":
    inicializar_db()
    app.run(host="0.0.0.0", port=5000, debug=False)
