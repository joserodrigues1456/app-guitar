package com.jose.afinador

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.*
import android.media.*
import android.os.*
import android.view.Gravity
import android.view.View
import android.widget.*
import kotlin.math.*

class Meter(c: Context) : View(c) {
    var cents = 0.0; var cor = Color.GRAY; var ativo = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val cy = h * 0.65f; val pad = 24f
        p.style = Paint.Style.FILL; p.color = Color.rgb(38, 42, 50)
        cv.drawRoundRect(pad, cy - 8, w - pad, cy + 8, 8f, 8f, p)
        p.color = Color.argb(90, 76, 217, 100)
        val zw = (w - 2 * pad) * 0.1f
        cv.drawRoundRect(w / 2 - zw / 2, cy - 8, w / 2 + zw / 2, cy + 8, 8f, 8f, p)
        p.color = Color.rgb(110, 117, 130); p.strokeWidth = 3f
        for (i in -5..5) {
            val x = w / 2 + i * (w - 2 * pad) / 10f; val len = if (i == 0) 40f else 20f
            cv.drawLine(x, cy - len - 14, x, cy - 14, p)
        }
        if (ativo) {
            val x = w / 2 + (cents.coerceIn(-50.0, 50.0) / 50.0).toFloat() * (w / 2 - pad)
            p.color = cor; cv.drawCircle(x, cy, 22f, p)
        }
    }
}

class Afinacao(val nome: String, val midi: IntArray)

class MainActivity : Activity(), SensorEventListener {
    private val notas = arrayOf("C","C#","D","D#","E","F","F#","G","G#","A","A#","B")
    private val afinacoes = listOf(
        Afinacao("Padrão", intArrayOf(40, 45, 50, 55, 59, 64)),
        Afinacao("Drop D", intArrayOf(38, 45, 50, 55, 59, 64)),
        Afinacao("Meio tom abaixo", intArrayOf(39, 44, 49, 54, 58, 63)),
        Afinacao("Tom abaixo (D)", intArrayOf(38, 43, 48, 53, 57, 62)),
        Afinacao("DADGAD", intArrayOf(38, 45, 50, 55, 57, 62)),
        Afinacao("Open G", intArrayOf(38, 43, 50, 55, 59, 62)),
        Afinacao("Open D", intArrayOf(38, 45, 50, 54, 57, 62))
    )
    private var afin = 0
    private var lastIdx = -1
    private var fixa = -1   // -1 = corda automática; 0..5 = corda fixada pelo utilizador

    private val BG = Color.rgb(15, 17, 21)
    private val AZUL = Color.rgb(80, 160, 255)
    private val OK = Color.rgb(76, 217, 100)
    private val AVISO = Color.rgb(255, 170, 0)
    private val ERRO = Color.rgb(255, 90, 80)

    private lateinit var tvEstado: TextView; private lateinit var tvNota: TextView
    private lateinit var tvHz: TextView; private lateinit var tvDica: TextView
    private lateinit var meter: Meter
    private val btnsAfin = mutableListOf<Button>()
    private val tvsCordas = mutableListOf<TextView>()
    private val ui = Handler(Looper.getMainLooper())
    private val hist = ArrayList<Double>()
    @Volatile private var micOn = false
    private var micThread: Thread? = null
    private var modo = 0   // 0 parado, 1 microfone, 2 vibração
    private val VIB = Color.rgb(190, 130, 255)
    private lateinit var btnMic: Button; private lateinit var btnVib: Button; private lateinit var btnStop: Button
    private lateinit var tvInfo: TextView
    private lateinit var sm: SensorManager
    private var acc: Sensor? = null
    private val ts = DoubleArray(4096); private val vx = DoubleArray(4096)
    private val vy = DoubleArray(4096); private val vz = DoubleArray(4096)
    private var n = 0; private var head = 0
    private var vibOn = false
    @Volatile private var calculando = false

    private fun dp(v: Float) = v * resources.displayMetrics.density
    private fun nomeNota(m: Int) = notas[((m % 12) + 12) % 12] + (m / 12 - 1)
    private fun freq(m: Int) = 440.0 * 2.0.pow((m - 69) / 12.0)

    private fun estilo(b: TextView, ativo: Boolean, cor: Int) {
        b.background = GradientDrawable().apply {
            cornerRadius = dp(12f)
            if (ativo) setColor(cor) else { setColor(Color.TRANSPARENT); setStroke(dp(1.5f).toInt(), Color.rgb(70, 76, 90)) }
        }
        b.setTextColor(if (ativo) Color.BLACK else Color.WHITE)
    }

    private fun txt(s: Float, cor: Int = Color.WHITE) = TextView(this).apply {
        textSize = s; setTextColor(cor); gravity = Gravity.CENTER
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        sm = getSystemService(SENSOR_SERVICE) as SensorManager
        acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val lay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(BG)
            val m = dp(20f).toInt(); setPadding(m, dp(40f).toInt(), m, m)
        }
        lay.addView(txt(24f).apply { text = "Afinador"; setTypeface(typeface, Typeface.BOLD) })

        // Afinações
        val rowA = LinearLayout(this).apply { setPadding(0, dp(16f).toInt(), 0, 0) }
        afinacoes.forEachIndexed { i, a ->
            val bt = Button(this).apply { text = a.nome; isAllCaps = false; textSize = 14f
                setPadding(dp(14f).toInt(), 0, dp(14f).toInt(), 0)
                setOnClickListener { afin = i; hist.clear(); lastIdx = fixa; semSinal(); atualizarUI() } }
            bt.layoutParams = LinearLayout.LayoutParams(-2, dp(44f).toInt()).apply { setMargins(4, 0, 4, 0) }
            btnsAfin.add(bt); rowA.addView(bt)
        }
        lay.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(rowA) })

        // Cordas da afinação
        val rowC = LinearLayout(this).apply { setPadding(0, dp(14f).toInt(), 0, 0) }
        for (i in 0 until 6) {
            val t = txt(16f).apply { setTypeface(typeface, Typeface.BOLD) }
            t.layoutParams = LinearLayout.LayoutParams(0, dp(44f).toInt(), 1f).apply { setMargins(4, 0, 4, 0) }
            t.setOnClickListener { fixa = if (fixa == i) -1 else i; hist.clear(); lastIdx = fixa; semSinal(); atualizarUI() }
            tvsCordas.add(t); rowC.addView(t)
        }
        lay.addView(rowC)

        val rowM = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, dp(14f).toInt(), 0, 0) }
        btnMic = Button(this).apply { text = "Microfone"; setOnClickListener { iniciarMic() } }
        btnVib = Button(this).apply { text = "Vibração"; setOnClickListener { iniciarVib() } }
        btnStop = Button(this).apply { text = "Parar"; setOnClickListener { parar(); semSinal(); lastIdx = fixa; atualizarUI() } }
        listOf(btnMic to 1.2f, btnVib to 1.2f, btnStop to 0.8f).forEach { (bt, w) ->
            bt.isAllCaps = false; bt.textSize = 15f
            bt.layoutParams = LinearLayout.LayoutParams(0, dp(52f).toInt(), w).apply { setMargins(4, 0, 4, 0) }
            rowM.addView(bt)
        }
        lay.addView(rowM)

        tvEstado = txt(15f).apply { setPadding(0, dp(12f).toInt(), 0, 0) }; lay.addView(tvEstado)
        tvNota = txt(110f).apply { setTypeface(typeface, Typeface.BOLD) }; lay.addView(tvNota)
        tvHz = txt(18f, Color.LTGRAY); lay.addView(tvHz)
        tvDica = txt(20f).apply { setPadding(0, dp(8f).toInt(), 0, 0); setTypeface(typeface, Typeface.BOLD) }; lay.addView(tvDica)
        meter = Meter(this).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(90f).toInt()) }; lay.addView(meter)
        tvInfo = txt(13f, Color.GRAY).apply { setPadding(0, dp(10f).toInt(), 0, 0) }; lay.addView(tvInfo)
        tvInfo.text = "Sensor: ${acc?.name ?: "nenhum"}"

        setContentView(ScrollView(this).apply { setBackgroundColor(BG); addView(lay) })
        semSinal(); atualizarUI()
    }

    private fun atualizarUI() {
        btnsAfin.forEachIndexed { i, b -> estilo(b, i == afin, Color.WHITE) }
        val a = afinacoes[afin]
        tvsCordas.forEachIndexed { i, t ->
            t.text = nomeNota(a.midi[i]); estilo(t, i == lastIdx, AZUL)
        }
        estilo(btnMic, modo == 1, AZUL); estilo(btnVib, modo == 2, VIB); estilo(btnStop, false, ERRO)
        when (modo) {
            1 -> { tvEstado.text = "● A ouvir (microfone) - toca uma corda"; tvEstado.setTextColor(AZUL) }
            2 -> { tvEstado.text = if (fixa >= 0) "● Vibração - corda fixa: ${nomeNota(a.midi[fixa])} (toca na caixa para voltar ao automático)" else "● Vibração automática - toca numa caixa de corda para a fixar (melhor nos graves)"; tvEstado.setTextColor(VIB) }
            else -> { tvEstado.text = "Parado - escolhe a afinação e um modo"; tvEstado.setTextColor(Color.GRAY) }
        }
    }

    private fun semSinal() {
        tvNota.text = "--"; tvNota.setTextColor(Color.rgb(90, 96, 110))
        tvHz.text = "0 Hz"; tvDica.text = ""; meter.ativo = false; meter.invalidate()
    }

    private fun mostrar(f: Double) {
        val a = afinacoes[afin]
        var bi = 0; var bc = 1e9
        if (fixa >= 0) { bi = fixa; bc = 1200 * log2(f / freq(a.midi[fixa])) }
        else a.midi.forEachIndexed { i, m -> val c = 1200 * log2(f / freq(m)); if (abs(c) < abs(bc)) { bc = c; bi = i } }
        if (bi != lastIdx) { hist.clear(); lastIdx = bi }
        hist.add(bc); if (hist.size > 5) hist.removeAt(0)
        val c = hist.sorted()[hist.size / 2]
        val lim = if (modo == 2) 10.0 else 5.0
        val cor = when { abs(c) <= lim -> OK; abs(c) <= 25 -> AVISO; else -> ERRO }
        tvNota.text = nomeNota(a.midi[bi]); tvNota.setTextColor(cor)
        tvHz.text = "%.1f Hz  (%+.0f cents)".format(f, c)
        tvDica.text = when { abs(c) <= lim -> "Afinada!"; c < 0 -> "Grave: aperta a corda"; else -> "Aguda: afrouxa a corda" }
        tvDica.setTextColor(cor)
        meter.cents = c; meter.cor = cor; meter.ativo = true; meter.invalidate()
        atualizarUI()
    }

    private fun parar() {
        micOn = false; micThread?.join(300); micThread = null
        if (vibOn) { sm.unregisterListener(this); vibOn = false }
        ui.removeCallbacksAndMessages(null)
        modo = 0
    }

    private fun iniciarMic() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return }
        parar(); hist.clear(); lastIdx = fixa; semSinal(); micOn = true; modo = 1; atualizarUI()
        micThread = Thread {
            val sr = 44100; val size = 4096
            val minB = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, max(minB, size * 2))
            val sb = ShortArray(size); val fb = DoubleArray(size)
            rec.startRecording()
            while (micOn) {
                var r = 0; while (r < size && micOn) r += rec.read(sb, r, size - r)
                for (i in 0 until size) fb[i] = sb[i] / 32768.0
                val f = autoCorr(fb, sr)
                if (f > 0) ui.post { if (micOn) mostrar(f) }
            }
            rec.stop(); rec.release()
        }.also { it.start() }
    }

    // ---------- VIBRAÇÃO ----------
    private fun iniciarVib() {
        parar(); hist.clear(); lastIdx = fixa; semSinal(); n = 0; head = 0
        val a = acc ?: run { tvInfo.text = "Sem acelerómetro"; return }
        sm.registerListener(this, a, 2500)  // 400 Hz
        vibOn = true; modo = 2; atualizarUI()
        ui.post(object : Runnable { override fun run() { if (vibOn) { analisarVib(); ui.postDelayed(this, 1000) } } })
    }

    override fun onSensorChanged(e: SensorEvent) {
        ts[head] = e.timestamp / 1e9; vx[head] = e.values[0].toDouble()
        vy[head] = e.values[1].toDouble(); vz[head] = e.values[2].toDouble()
        head = (head + 1) % ts.size; if (n < ts.size) n++
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    private fun analisarVib() {
        if (calculando) return
        if (n < 100) { tvInfo.text = "A recolher dados..."; return }
        val last = (head - 1 + ts.size) % ts.size
        val idx = (0 until n).map { (head - n + it + ts.size) % ts.size }.filter { ts[last] - ts[it] <= (if (fixa >= 0) 5.0 else 3.0) }
        val N = idx.size
        if (N < 100) return
        val tt = DoubleArray(N) { ts[idx[it]] - ts[idx[0]] }
        val taxa = (N - 1) / tt[N - 1]
        val w = DoubleArray(N) { 0.5 - 0.5 * cos(2 * PI * it / (N - 1)) }
        val ax = listOf(vx, vy, vz).map { a ->
            val m = idx.sumOf { a[it] } / N
            DoubleArray(N) { (a[idx[it]] - m) }
        }
        val rms = sqrt(ax.sumOf { a -> a.sumOf { it * it } } / (N * 3))
        if (rms < 0.001) { semSinal(); tvInfo.text = "Taxa %d Hz | sem vibração (RMS %.4f)".format(taxa.roundToInt(), rms); return }
        val a0 = DoubleArray(N) { ax[0][it] * w[it] }
        val a1 = DoubleArray(N) { ax[1][it] * w[it] }
        val a2 = DoubleArray(N) { ax[2][it] * w[it] }
        val afinL = afin
        val fixaL = fixa
        val limiar = if (fixaL >= 0) 4.0 else 6.0
        val alvos = if (fixaL >= 0) listOf(freq(afinacoes[afinL].midi[fixaL])) else afinacoes[afinL].midi.map { freq(it) }
        calculando = true
        Thread {
            var melhorR = 0.0; var melhorF = 0.0
            for (f0 in alvos) {
                val harm = max(1, min(4, floor(380.0 / f0).toInt()))
                val fMin = f0 * 0.92; val passo = f0 * 0.001; val total = 161
                val pw = DoubleArray(total)
                for (q in 0 until total) {
                    val f = fMin + q * passo; var p = 0.0
                    for (h in 1..harm) {
                        val fh = f * h
                        var r0 = 0.0; var i0 = 0.0; var r1 = 0.0; var i1 = 0.0; var r2 = 0.0; var i2 = 0.0
                        for (j in 0 until N) {
                            val ang = 2 * PI * fh * tt[j]; val c = cos(ang); val sn = sin(ang)
                            r0 += a0[j] * c; i0 -= a0[j] * sn
                            r1 += a1[j] * c; i1 -= a1[j] * sn
                            r2 += a2[j] * c; i2 -= a2[j] * sn
                        }
                        p += r0 * r0 + i0 * i0 + r1 * r1 + i1 * i1 + r2 * r2 + i2 * i2
                    }
                    pw[q] = p
                }
                var qm = 1; for (q in 1 until total - 1) if (pw[q] > pw[qm]) qm = q
                val mediana = pw.sorted()[total / 2]
                val razao = if (mediana > 0) pw[qm] / mediana else 0.0
                if (razao > melhorR) {
                    val a = pw[qm - 1]; val m = pw[qm]; val z = pw[qm + 1]
                    val d = a - 2 * m + z
                    val sh = if (d == 0.0) 0.0 else 0.5 * (a - z) / d
                    melhorR = razao; melhorF = fMin + (qm + sh) * passo
                }
            }
            ui.post {
                calculando = false
                if (modo != 2 || afinL != afin || fixaL != fixa) return@post
                if (melhorR < limiar) {
                    semSinal()
                    tvInfo.text = "Taxa %d Hz | sinal fraco (pico %.1fx): aperta o telemóvel à guitarra e toca mais forte".format(taxa.roundToInt(), melhorR)
                } else {
                    mostrar(melhorF)
                    tvInfo.text = "Taxa %d Hz | pico %.0fx | RMS %.3f".format(taxa.roundToInt(), melhorR, rms)
                }
            }
        }.start()
    }

    private fun autoCorr(b: DoubleArray, sr: Int): Double {
        val e0 = b.sumOf { it * it }
        val rms = sqrt(e0 / b.size)
        if (rms < 0.003) return -1.0                       // só ignora silêncio quase total
        val minL = sr / 500; val maxL = sr / 60
        val c = DoubleArray(maxL + 2)
        for (l in minL..maxL + 1) { var s = 0.0; for (i in 0 until b.size - l) s += b[i] * b[i + l]; c[l] = s }
        val mx = c.max()
        var best = -1
        for (l in minL + 1..maxL) if (c[l] > c[l - 1] && c[l] >= c[l + 1] && c[l] > 0.85 * mx) { best = l; break }
        if (best < 0) return -1.0
        val clareza = c[best] / (e0 * (b.size - best) / b.size)   // 1 = nota pura, 0 = ruído
        if (clareza < 0.3) return -1.0
        val a = c[best - 1]; val m = c[best]; val z = c[best + 1]
        val d = 2 * (a - 2 * m + z)
        val sh = if (d == 0.0) 0.0 else (a - z) / d
        return sr / (best + sh)
    }

    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) {
        if (c == 1 && r.firstOrNull() == PackageManager.PERMISSION_GRANTED) iniciarMic()
    }
    override fun onPause() { super.onPause(); parar(); semSinal(); lastIdx = fixa; atualizarUI() }
}
