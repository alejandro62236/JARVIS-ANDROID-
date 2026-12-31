package com.jarvis.asistente

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow

/** Calculadora limitada (port de calcular_seguro): + - * / // % ** y paréntesis. */
object Calculadora {
    fun evaluar(expr: String): Double = Parser(expr).parse()

    fun formatear(d: Double): String =
        if (d == floor(d) && abs(d) < 1e15) d.toLong().toString() else d.toString()

    private class Parser(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun error(): Nothing = throw IllegalArgumentException("Solo acepto operaciones aritméticas sencillas")
        fun cero(r: Double) { if (r == 0.0) throw IllegalArgumentException("división entre cero") }

        fun parse(): Double {
            val v = expr(); ws()
            if (i != s.length) error()
            return v
        }
        fun expr(): Double {
            var v = term()
            while (true) {
                ws()
                if (i < s.length && (s[i] == '+' || s[i] == '-')) {
                    val op = s[i++]; val r = term()
                    v = if (op == '+') v + r else v - r
                } else return v
            }
        }
        fun term(): Double {
            var v = unary()
            while (true) {
                ws()
                if (i >= s.length) return v
                if (s.startsWith("//", i)) { i += 2; val r = unary(); cero(r); v = floor(v / r) }
                else if (s[i] == '*' && !s.startsWith("**", i)) { i++; v *= unary() }
                else if (s[i] == '/') { i++; val r = unary(); cero(r); v /= r }
                else if (s[i] == '%') { i++; val r = unary(); cero(r); v -= floor(v / r) * r }
                else return v
            }
        }
        fun unary(): Double {
            ws()
            if (i < s.length && s[i] == '+') { i++; return unary() }
            if (i < s.length && s[i] == '-') { i++; return -unary() }
            return power()
        }
        fun power(): Double {
            val b = atom(); ws()
            if (s.startsWith("**", i)) {
                i += 2
                val e = unary()
                if (abs(e) > 8) throw IllegalArgumentException("Exponente demasiado grande")
                return b.pow(e)
            }
            return b
        }
        fun atom(): Double {
            ws()
            if (i >= s.length) error()
            if (s[i] == '(') {
                i++
                val v = expr(); ws()
                if (i >= s.length || s[i] != ')') error()
                i++
                return v
            }
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            if (start == i) error()
            return s.substring(start, i).toDoubleOrNull() ?: error()
        }
    }
}
