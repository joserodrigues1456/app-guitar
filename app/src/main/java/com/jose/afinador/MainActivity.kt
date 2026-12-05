package com.jose.afinador

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.*
import android.media.*
import android.os.*
import android.view.Gravity
import android.widget.*
import kotlin.math.*

class MainActivity : Activity(), SensorEventListener {
    private val notas = arrayOf("C","C#","D","D#","E","F","F#","G","G#","A","A#","B")
    private val cordas = listOf("E2 (6ª)" to 82.41, "A2 (5ª)" to 110.0, "D3 (4ª)" to 146.83,
        "G3 (3ª)" to 196.0, "B3 (2ª)" to 246.94, "E4 (1ª)" to 329.63)
    private var alvo = 82.41
    private lateinit var tvNota: TextView; private lateinit var tvHz: TextView
    private lateinit var tvInfo: TextView; private lateinit var medidor: SeekBar
    private val ui = Handler(Looper.getMainLooper())

    // Vibração
    private lateinit var sm: SensorManager
    private var acc: Sensor? = null
    private val ts = DoubleArray(4096); private val vx = DoubleArray(4096)
    private val vy = DoubleArray(4096); private val vz = DoubleArray(4096)
    private var n = 0; private var head = 0
    private var vibOn = false
    // Microfone
    @Volatile private var micOn = false
    private var micThread: Thread? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        sm = getSystemService(SENSOR_SERVICE) as SensorManager
        acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val lay = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.rgb(17,17,17)); setPadding(40,100,40,40) }
        fun tv(s: Float) = TextView(this).apply { textSize = s; setTextColor(Color.WHITE); gravity = Gravity.CENTER }
        lay.addView(tv(26f).apply { text = "Afinador" })
        val sp = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, cordas.map { it.first })
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, i: Int, id: Long) { alvo = cordas[i].second }
                override fun onNothingSelected(p: AdapterView<*>?) {} }
            setBackgroundColor(Color.LTGRAY) }
        lay.addView(sp)
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
        row.addView(Button(this).apply { text = "Microfone"; setOnClickListener { iniciarMic() } })
        row.addView(Button(this).apply { text = "Vibração"; setOnClickListener { iniciarVib() } })
        lay.addView(row)
        tvNota = tv(90f).apply { text = "--" }; lay.addView(tvNota)
        tvHz = tv(18f).apply { text = "0 Hz" }; lay.addView(tvHz)
        medidor = SeekBar(this).apply { max = 100; progress = 50; isEnabled = false; setPadding(20,60,20,60) }
        lay.addView(medidor)
        tvInfo = tv(14f).apply { setTextColor(Color.GRAY) }; lay.addView(tvInfo)
        val maxHz = acc?.minDelay?.takeIf { it > 0 }?.let { 1e6 / it } ?: 0.0
        tvInfo.text = "Sensor: ${acc?.name ?: "nenhum"}\nMáx. teórico: ${maxHz.roundToInt()} Hz"
        setContentView(lay)
    }

    private fun mostrar(f: Double, cents: Double) {
        val midi = 69 + 12 * log2(f / 440); val m = midi.roundToInt()
        tvNota.text = notas[((m % 12) + 12) % 12]
        tvHz.text = "%.1f Hz (%+.0f cents)".format(f, cents)
        medidor.progress = (50 + cents.coerceIn(-50.0, 50.0)).roundToInt()
        tvNota.setTextColor(if (abs(cents) < 5) Color.GREEN else Color.rgb(255,153,0))
    }

    private fun parar() {
        micOn = false; micThread?.join(300); micThread = null
        if (vibOn) { sm.unregisterListener(this); vibOn = false }
        ui.removeCallbacksAndMessages(null)
    }

    // ---------- MICROFONE ----------
    private fun iniciarMic() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return }
        parar(); micOn = true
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
                if (f > 0) { val midi = 69 + 12 * log2(f / 440); val c = (midi - midi.roundToInt()) * 100
                    ui.post { mostrar(f, c) } }
            }
            rec.stop(); rec.release()
        }.also { it.start() }
        tvInfo.text = "Modo microfone ativo."
    }

    private fun autoCorr(b: DoubleArray, sr: Int): Double {
        val rms = sqrt(b.sumOf { it * it } / b.size); if (rms < 0.01) return -1.0
        val minL = sr / 500; val maxL = sr / 60
        val c = DoubleArray(maxL + 2)
        for (l in minL..maxL + 1) { var s = 0.0; for (i in 0 until b.size - l) s += b[i] * b[i + l]; c[l] = s }
        var best = -1
        for (l in minL + 1..maxL) if (c[l] > c[l-1] && c[l] >= c[l+1] && c[l] > 0.85 * c.max()) { best = l; break }
        if (best < 0) return -1.0
        val a = c[best-1]; val m = c[best]; val z = c[best+1]
        val sh = (a - z) / (2 * (a - 2*m + z)).let { if (it == 0.0) 1.0 else it }  // interpolação parabólica
        return sr / (best + sh)
    }

    // ---------- VIBRAÇÃO ----------
    private fun iniciarVib() {
        parar(); n = 0; head = 0
        val a = acc ?: run { tvInfo.text = "Sem acelerómetro"; return }
        sm.registerListener(this, a, 0)  // 0 µs = o mais rápido possível
        vibOn = true
        tvInfo.text = "Encosta o telemóvel ao corpo da guitarra e toca a corda escolhida."
        ui.post(object : Runnable { override fun run() { if (vibOn) { analisarVib(); ui.postDelayed(this, 300) } } })
    }

    override fun onSensorChanged(e: SensorEvent) {
        ts[head] = e.timestamp / 1e9; vx[head] = e.values[0].toDouble()
        vy[head] = e.values[1].toDouble(); vz[head] = e.values[2].toDouble()
        head = (head + 1) % ts.size; if (n < ts.size) n++
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    private fun analisarVib() {
        if (n < 60) return
        val last = (head - 1 + ts.size) % ts.size
        val idx = (0 until n).map { (head - n + it + ts.size) % ts.size }.filter { ts[last] - ts[it] <= 1.5 }
        if (idx.size < 60) return
        val t0 = ts[idx.first()]; val dur = ts[last] - t0; val taxa = (idx.size - 1) / dur
        val eixos = listOf(vx, vy, vz)
        val med = eixos.map { ax -> idx.sumOf { ax[it] } / idx.size }
        var rms = 0.0; eixos.forEachIndexed { k, ax -> idx.forEach { rms += (ax[it] - med[k]).pow(2) } }
        rms = sqrt(rms / (idx.size * 3))
        if (rms < 0.02) { tvInfo.text = "Taxa real: ${taxa.roundToInt()} Hz | sem vibração"; return }
        // Varre ±5% à volta da corda escolhida (DFT com timestamps reais → lida com aliasing)
        var best = alvo; var bestP = 0.0; var f = alvo * 0.95
        while (f <= alvo * 1.05) {
            var p = 0.0
            eixos.forEachIndexed { k, ax -> var re = 0.0; var im = 0.0
                for (i in idx) { val ang = 2 * PI * f * (ts[i] - t0); val v = ax[i] - med[k]
                    re += v * cos(ang); im -= v * sin(ang) }
                p += re * re + im * im }
            if (p > bestP) { bestP = p; best = f }
            f += 0.05
        }
        mostrar(best, 1200 * log2(best / alvo))
        val nyq = if (taxa / 2 > alvo) "sem aliasing" else "com correção de alias"
        tvInfo.text = "Taxa real: ${taxa.roundToInt()} Hz | RMS %.3f | %s".format(rms, nyq)
    }

    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) {
        if (c == 1 && r.firstOrNull() == PackageManager.PERMISSION_GRANTED) iniciarMic()
    }
    override fun onPause() { super.onPause(); parar() }
}
