package com.rubiksanimator.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.DialogInterface
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var controlPanel: View
    private lateinit var etFormula: EditText
    private lateinit var seekTps: SeekBar
    private lateinit var tvTpsValue: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvExportRes: TextView
    private lateinit var btnPlay: MaterialButton
    private lateinit var btnReset: MaterialButton
    private lateinit var btnExport: MaterialButton
    private lateinit var btnSmartCube: MaterialButton
    private lateinit var btnResetCube: MaterialButton
    private lateinit var btnRecord: MaterialButton
    private lateinit var btnExportLog: MaterialButton
    private lateinit var switchGreenScreen: SwitchCompat

    // Smart cube
    private var smartCubeManager: SmartCubeManager? = null
    private var scanDialog: AlertDialog? = null
    private var smartCubeConnected = false

    // Move batching queue for smart cube real-time follow
    private val smartCubeMoveQueue = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private var moveFlushRunnable: Runnable? = null
    private val moveFlushHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private var isBusy = false
    private var isExporting = false
    private var originalOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    private lateinit var projectionManager: MediaProjectionManager
    private var pendingFormula: String? = null
    private var pendingDurationMs: Long = 0L
    private var pendingGreenScreen = false

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            startScreenRecordService(result.resultCode, result.data!!)
        } else {
            exitExportMode()
            setBusy(false)
            setStatus(getString(R.string.status_ready))
            Toast.makeText(this, R.string.err_record_permission, Toast.LENGTH_SHORT).show()
        }
    }

    private val recordReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ScreenRecordService.ACTION_RECORD_COMPLETE -> {
                    val path = intent.getStringExtra(ScreenRecordService.EXTRA_OUTPUT_PATH)
                    exitExportMode()
                    setBusy(false)
                    setStatus(getString(R.string.video_saved, path ?: ""))
                    if (path != null) {
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.video_saved, path),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                ScreenRecordService.ACTION_RECORD_ERROR -> {
                    val msg = intent.getStringExtra(ScreenRecordService.EXTRA_ERROR_MSG)
                    exitExportMode()
                    setBusy(false)
                    setStatus(getString(R.string.err_record_failed, msg ?: ""))
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.err_record_failed, msg ?: ""),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        controlPanel = findViewById(R.id.controlPanel)
        etFormula = findViewById(R.id.etFormula)
        seekTps = findViewById(R.id.seekTps)
        tvTpsValue = findViewById(R.id.tvTpsValue)
        tvStatus = findViewById(R.id.tvStatus)
        tvExportRes = findViewById(R.id.tvExportRes)
        btnPlay = findViewById(R.id.btnPlay)
        btnReset = findViewById(R.id.btnReset)
        btnExport = findViewById(R.id.btnExport)
        btnSmartCube = findViewById(R.id.btnSmartCube)
        btnResetCube = findViewById(R.id.btnResetCube)
        btnRecord = findViewById(R.id.btnRecord)
        btnExportLog = findViewById(R.id.btnExportLog)
        switchGreenScreen = findViewById(R.id.switchGreenScreen)

        projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        setupWebView()
        setupSmartCube()

        seekTps.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val tps = progress.coerceAtLeast(1)
                tvTpsValue.text = tps.toString()
                webView.evaluateJavascript("setTps($tps);", null)
                updateDuration()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        switchGreenScreen.setOnCheckedChangeListener { _, isChecked ->
            webView.evaluateJavascript("setGreenScreen($isChecked);", null)
        }

        etFormula.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { updateDuration() }
            override fun beforeTextChanged(s: CharSequence?, p1: Int, p2: Int, p3: Int) {}
            override fun onTextChanged(s: CharSequence?, p1: Int, p2: Int, p3: Int) {}
        })

        btnPlay.setOnClickListener { onPlayClicked() }
        btnReset.setOnClickListener {
            webView.evaluateJavascript("resetCube();", null)
            setStatus(getString(R.string.status_ready))
        }
        btnExport.setOnClickListener { onExportClicked() }
        btnSmartCube.setOnClickListener { onSmartCubeClicked() }
        btnResetCube.setOnClickListener { onResetCubeClicked() }
        btnRecord.setOnClickListener { onRecordClicked() }
        btnExportLog.setOnClickListener { exportDebugLog() }

        val filter = IntentFilter().apply {
            addAction(ScreenRecordService.ACTION_RECORD_COMPLETE)
            addAction(ScreenRecordService.ACTION_RECORD_ERROR)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(recordReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(recordReceiver, filter)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
                    .launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = true
        }
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(WebAppInterface(), "Android")
        webView.loadUrl("file:///android_asset/web/index.html")
    }

    // ========== Smart Cube ==========
    private val blePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result.values.all { it }
        if (granted) {
            startSmartCubeScan()
        } else {
            Toast.makeText(this, R.string.smart_cube_permission_required, Toast.LENGTH_LONG).show()
        }
    }

    private fun setupSmartCube() {
        smartCubeManager = SmartCubeManager(this)
        smartCubeManager?.setListener(object : SmartCubeManager.Listener {
            override fun onScanResult(devices: List<SmartCubeManager.ScannedDevice>) {
                runOnUiThread { updateScanDialog(devices) }
            }

            override fun onConnected(deviceName: String, cubeType: SmartCubeManager.CubeType) {
                runOnUiThread {
                    smartCubeConnected = true
                    scanDialog?.dismiss()
                    btnSmartCube.text = getString(R.string.btn_disconnect_cube)
                    btnResetCube.isEnabled = true
                    btnRecord.isEnabled = true
                    setStatus(getString(R.string.smart_cube_connected, deviceName))
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.smart_cube_connected, deviceName),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }

            override fun onDisconnected() {
                runOnUiThread {
                    smartCubeConnected = false
                    btnSmartCube.text = getString(R.string.btn_connect_cube)
                    btnResetCube.isEnabled = false
                    btnRecord.isEnabled = false
                    btnRecord.text = getString(R.string.btn_record_scramble)
                    setStatus(getString(R.string.smart_cube_disconnected))
                }
            }

            override fun onMove(move: String) {
                runOnUiThread {
                    Log.d(TAG, "Smart cube move: $move")
                    smartCubeMoveQueue.add(move)
                    scheduleMoveFlush()
                    if (smartCubeManager?.isRecording() == true) {
                        val count = smartCubeManager?.getRecordedMoves()?.split(" ")?.size ?: 0
                        setStatus(getString(R.string.smart_cube_recording) + " ($count 步)")
                    } else {
                        setStatus(getString(R.string.smart_cube_move, move))
                    }
                }
            }

            override fun onCubeState(facelets: String) {
                Log.d(TAG, "Cube state: $facelets")
            }

            override fun onBatteryLevel(level: Int) {
                runOnUiThread {
                    if (level >= 0) {
                        setStatus(getString(R.string.smart_cube_battery, level))
                    }
                }
            }

            override fun onError(message: String) {
                runOnUiThread {
                    scanDialog?.dismiss()
                    setStatus(message)
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                }
            }

            override fun onLog(message: String) {
                Log.d(TAG, "SmartCube: $message")
            }
        })
    }

    private fun onSmartCubeClicked() {
        if (smartCubeConnected) {
            smartCubeManager?.disconnect()
        } else {
            if (!smartCubeManager!!.isBluetoothEnabled()) {
                Toast.makeText(this, R.string.smart_cube_bt_disabled, Toast.LENGTH_LONG).show()
                return
            }
            if (!smartCubeManager!!.hasBluetoothPermission()) {
                val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
                } else {
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
                }
                blePermissionLauncher.launch(perms)
            } else {
                startSmartCubeScan()
            }
        }
    }

    private fun startSmartCubeScan() {
        setStatus(getString(R.string.smart_cube_scanning))
        smartCubeManager?.startScan()

        scanDialog = AlertDialog.Builder(this)
            .setTitle(R.string.smart_cube_scan_title)
            .setMessage(getString(R.string.smart_cube_scanning) + "\n" + getString(R.string.smart_cube_support_hint))
            .setNegativeButton(R.string.smart_cube_scan_cancel) { _, _ ->
                setStatus(getString(R.string.status_ready))
            }
            .setOnDismissListener {
                setStatus(getString(R.string.status_ready))
            }
            .create()
        scanDialog?.show()
    }

    private var scanDebounceHandler: Handler? = null
    private var lastDevices: List<SmartCubeManager.ScannedDevice>? = null

    private fun updateScanDialog(devices: List<SmartCubeManager.ScannedDevice>) {
        if (devices.isEmpty()) return

        if (lastDevices != null && devices.size == lastDevices?.size && 
            devices.all { d -> lastDevices?.any { it.device.address == d.device.address } == true }) {
            return
        }
        lastDevices = devices

        scanDebounceHandler?.removeCallbacksAndMessages(null)
        scanDebounceHandler = Handler(Looper.getMainLooper())
        scanDebounceHandler?.postDelayed({
            val items = devices.map { "${it.name} (${it.rssi} dBm)" }.toTypedArray()

            if (scanDialog != null && scanDialog!!.isShowing) {
                scanDialog?.dismiss()
            }

            scanDialog = AlertDialog.Builder(this)
                .setTitle(R.string.smart_cube_scan_title)
                .setItems(items) { _, which ->
                    if (which < devices.size) {
                        val device = devices[which]
                        setStatus("正在连接 ${device.name}...")
                        smartCubeManager?.connect(device)
                    }
                }
                .setNegativeButton(R.string.smart_cube_scan_cancel) { _, _ ->
                    setStatus(getString(R.string.status_ready))
                }
                .setOnDismissListener {
                    setStatus(getString(R.string.status_ready))
                }
                .create()
            scanDialog?.show()
        }, 500)
    }

    private fun onRecordClicked() {
        if (!smartCubeConnected) {
            Toast.makeText(this, R.string.smart_cube_permission_required, Toast.LENGTH_SHORT).show()
            return
        }

        if (smartCubeManager?.isRecording() == true) {
            // Stop recording and apply formula
            val formula = smartCubeManager?.stopRecording() ?: ""
            val moveCount = formula.split(" ").filter { it.isNotEmpty() }.size
            btnRecord.text = getString(R.string.btn_record_scramble)
            setStatus(getString(R.string.smart_cube_record_done, moveCount))

            if (moveCount > 0) {
                // Fill the formula into the EditText
                etFormula.setText(formula)
                // Reset cube and play
                webView.evaluateJavascript("resetCube();", null)
                Toast.makeText(this, R.string.smart_cube_apply_formula, Toast.LENGTH_SHORT).show()
            }
        } else {
            // Start recording
            smartCubeManager?.startRecording()
            btnRecord.text = getString(R.string.btn_stop_recording)
            setStatus(getString(R.string.smart_cube_recording))
            // Reset the 3D cube to solved state
            webView.evaluateJavascript("resetCube();", null)
            Toast.makeText(this, R.string.smart_cube_recording, Toast.LENGTH_SHORT).show()
        }
    }

    private fun onResetCubeClicked() {
        webView.evaluateJavascript("resetCube();", null)
        setStatus("魔方已重置为还原状态")
        Toast.makeText(this, "魔方已重置为还原状态", Toast.LENGTH_SHORT).show()
    }

    private fun exportDebugLog() {
        Thread {
            try {
                val logFile = File(getExternalFilesDir(null), "rubiks_debug_${System.currentTimeMillis()}.txt")
                
                logFile.outputStream().bufferedWriter().use { writer ->
                    writer.write("=== Rubik's Cube Animator Debug Log ===")
                    writer.newLine()
                    writer.write("时间: ${android.text.format.DateFormat.format("yyyy-MM-dd HH:mm:ss", java.util.Date())}")
                    writer.newLine()
                    writer.write("应用版本: ${packageManager.getPackageInfo(packageName, 0).versionName}")
                    writer.newLine()
                    writer.write("设备型号: ${android.os.Build.MODEL}")
                    writer.newLine()
                    writer.write("Android版本: ${android.os.Build.VERSION.RELEASE}")
                    writer.newLine()
                    writer.write("SDK版本: ${android.os.Build.VERSION.SDK_INT}")
                    writer.newLine()
                    writer.write("========================================")
                    writer.newLine()
                    writer.newLine()
                    
                    val pid = android.os.Process.myPid()
                    
                    val cmd = arrayOf("logcat", "-d", "-v", "threadtime", "--pid", pid.toString())
                    val process = Runtime.getRuntime().exec(cmd)
                    
                    process.inputStream.bufferedReader().use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            writer.write(line!!)
                            writer.newLine()
                        }
                    }
                    
                    process.errorStream.bufferedReader().use { reader ->
                        var line: String?
                        val errorLines = StringBuilder()
                        while (reader.readLine().also { line = it } != null) {
                            errorLines.append(line)
                            errorLines.append("\n")
                        }
                        if (errorLines.isNotEmpty()) {
                            writer.newLine()
                            writer.write("=== logcat stderr ===")
                            writer.newLine()
                            writer.write(errorLines.toString())
                        }
                    }
                    
                    process.waitFor()
                }

                runOnUiThread {
                    val msg = "日志已保存到:\n${logFile.absolutePath}\n\n大小: ${logFile.length()} bytes\n\n请将此文件发送给开发者进行调试。"
                    setStatus("日志已导出")
                    AlertDialog.Builder(this)
                        .setTitle("调试日志已导出")
                        .setMessage(msg)
                        .setPositiveButton("好的", null)
                        .show()
                }
            } catch (e: Exception) {
                Log.e(TAG, "导出日志失败", e)
                runOnUiThread {
                    Toast.makeText(this, "导出日志失败: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun jsEscape(s: String): String {
        return s.replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
    }

    private fun onPlayClicked() {
        val formula = etFormula.text.toString().trim()
        if (formula.isEmpty()) {
            Toast.makeText(this, R.string.err_empty_formula, Toast.LENGTH_SHORT).show()
            return
        }
        setBusy(true)
        val tps = seekTps.progress.coerceAtLeast(1)
        webView.evaluateJavascript(
            "setTps($tps); startPlay('${jsEscape(formula)}');", null
        )
    }

    private fun onExportClicked() {
        val formula = etFormula.text.toString().trim()
        if (formula.isEmpty()) {
            Toast.makeText(this, R.string.err_empty_formula, Toast.LENGTH_SHORT).show()
            return
        }
        val tps = seekTps.progress.coerceAtLeast(1)
        val moves = formula.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val animMs = (moves.size.toDouble() / tps * 1000).toLong()
        pendingDurationMs = animMs + 1500L
        pendingFormula = formula
        pendingGreenScreen = switchGreenScreen.isChecked

        setBusy(true)
        setStatus(getString(R.string.status_recording))
        enterExportMode()

        projectionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun enterExportMode() {
        isExporting = true
        originalOrientation = requestedOrientation
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE

        controlPanel.visibility = View.GONE

        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        supportActionBar?.hide()

        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )

        val green = switchGreenScreen.isChecked
        webView.evaluateJavascript(
            "setGreenScreen($green); setExportView(true);", null
        )
    }

    private fun exitExportMode() {
        if (!isExporting) return
        isExporting = false

        requestedOrientation = originalOrientation

        controlPanel.visibility = View.VISIBLE

        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        supportActionBar?.show()

        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE

        val green = switchGreenScreen.isChecked
        webView.evaluateJavascript(
            "setGreenScreen($green); setExportView(false); resetCube();", null
        )
    }

    private fun startScreenRecordService(resultCode: Int, data: Intent) {
        val exportWidth = 1920
        val exportHeight = 1080
        val dpi = 320

        val intent = Intent(this, ScreenRecordService::class.java).apply {
            action = ScreenRecordService.ACTION_START
            putExtra(ScreenRecordService.EXTRA_RESULT_CODE, resultCode)
            putExtra(ScreenRecordService.EXTRA_RESULT_DATA, data)
            putExtra(ScreenRecordService.EXTRA_WIDTH, exportWidth)
            putExtra(ScreenRecordService.EXTRA_HEIGHT, exportHeight)
            putExtra(ScreenRecordService.EXTRA_DPI, dpi)
            putExtra(ScreenRecordService.EXTRA_DURATION, pendingDurationMs)
            putExtra(ScreenRecordService.EXTRA_GREEN_SCREEN, pendingGreenScreen)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }

        webView.postDelayed({
            if (!isBusy) return@postDelayed
            val tps = seekTps.progress.coerceAtLeast(1)
            val f = pendingFormula ?: return@postDelayed
            webView.evaluateJavascript(
                "resetCube(); setTps($tps); startPlay('${jsEscape(f)}');", null
            )
        }, 600)
    }

    private fun screenMetrics(): Triple<Int, Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        val maxSide = 1080
        val w: Int
        val h: Int
        if (metrics.widthPixels >= metrics.heightPixels) {
            w = minOf(metrics.widthPixels, maxSide)
            h = (w.toFloat() / metrics.widthPixels * metrics.heightPixels).toInt()
        } else {
            h = minOf(metrics.heightPixels, maxSide)
            w = (h.toFloat() / metrics.heightPixels * metrics.widthPixels).toInt()
        }
        return Triple(w, h, metrics.densityDpi)
    }

    private fun updateDuration() {
        val formula = etFormula.text.toString().trim()
        val tps = seekTps.progress.coerceAtLeast(1)
        if (formula.isEmpty()) {
            tvStatus.text = getString(R.string.status_ready)
            return
        }
        val moves = formula.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val seconds = moves.size.toDouble() / tps
        tvStatus.text = getString(R.string.duration_label, seconds)
    }

    private fun scheduleMoveFlush() {
        if (moveFlushRunnable != null) return
        moveFlushRunnable = Runnable {
            moveFlushRunnable = null
            flushMoveQueue()
        }
        moveFlushHandler.postDelayed(moveFlushRunnable!!, 16L)
    }

    private fun flushMoveQueue() {
        if (smartCubeMoveQueue.isEmpty()) return
        val moves = mutableListOf<String>()
        while (smartCubeMoveQueue.isNotEmpty() && moves.size < 20) {
            smartCubeMoveQueue.poll()?.let { moves.add(it) }
        }
        if (moves.isNotEmpty()) {
            val jsMoves = moves.joinToString(" ") { "'${jsEscape(it)}'" }
            webView.evaluateJavascript("queueMoves([$jsMoves]);", null)
            Log.d(TAG, "Flushed ${moves.size} moves to JS: ${moves.joinToString(" ")}")
        }
        if (smartCubeMoveQueue.isNotEmpty()) {
            scheduleMoveFlush()
        }
    }

    private fun setBusy(busy: Boolean) {
        isBusy = busy
        runOnUiThread {
            btnPlay.isEnabled = !busy
            btnReset.isEnabled = !busy
            btnExport.isEnabled = !busy
            etFormula.isEnabled = !busy
            seekTps.isEnabled = !busy
            switchGreenScreen.isEnabled = !busy
        }
    }

    private fun setStatus(text: String) {
        runOnUiThread { tvStatus.text = text }
    }

    inner class WebAppInterface {
        @JavascriptInterface
        fun onAnimationStart() {
            runOnUiThread {
                if (!isBusy) setStatus(getString(R.string.status_animating))
            }
        }

        @JavascriptInterface
        fun onAnimationComplete() {
            runOnUiThread {
                if (isBusy) {
                    setBusy(false)
                }
                setStatus(getString(R.string.status_done))
            }
        }

        @JavascriptInterface
        fun onProgress(current: Int, total: Int) {
            runOnUiThread {
                if (!isBusy) setStatus("$current / $total")
            }
        }

        @JavascriptInterface
        fun onError(message: String) {
            runOnUiThread {
                setBusy(false)
                setStatus(message)
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
            }
        }

        @JavascriptInterface
        fun onLog(message: String) {
            Log.d(TAG, "JS: $message")
        }
    }

    @Deprecated("Kept for older API compatibility")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        try { unregisterReceiver(recordReceiver) } catch (_: Exception) {}
        smartCubeManager?.disconnect()
        webView.destroy()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "RubiksCube"
    }
}
