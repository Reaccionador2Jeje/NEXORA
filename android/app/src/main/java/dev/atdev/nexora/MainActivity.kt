package dev.atdev.nexora

import android.app.Activity
import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.app.AlertDialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * NEXORA Android terminal frontend.
 * The Android terminal is the TTY frontend for the independent NEXORA Linux userspace.
 */
class MainActivity : Activity() {
    private lateinit var output: TextView
    private lateinit var input: EditText
    private lateinit var promptLabel: TextView
    private lateinit var scroll: ScrollView
    private lateinit var runtimeStatus: TextView
    private lateinit var folderStatus: TextView
    private lateinit var workingDirectory: File
    private val commandHistory = mutableListOf<String>()
    private var historyIndex = 0
    private var username = "user"
    private var hostname = "nexora"
    private lateinit var linuxRuntime: LinuxRuntimeEngine
    private lateinit var nexoraRuntime: NexoraMobileRuntime
    private var runtimeUid = 10000
    private var terminalReceiverRegistered = false
    private var qemuVmActive = false

    private val terminalReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                TerminalExecutionService.ACTION_OUTPUT ->
                    appendLine(intent.getStringExtra(TerminalExecutionService.EXTRA_OUTPUT).orEmpty())
                TerminalExecutionService.ACTION_FINISHED -> {
                    val code = intent.getIntExtra(TerminalExecutionService.EXTRA_EXIT_CODE, 1)
                    appendLine("[process exited with code $code]")
                    input.isEnabled = true
                    promptLabel.text = prompt
                    input.requestFocus()
                }
                TerminalExecutionService.ACTION_QEMU_INSTALL_FINISHED -> {
                    val success = intent.getBooleanExtra(TerminalExecutionService.EXTRA_QEMU_INSTALL_SUCCESS, false)
                    val message = intent.getStringExtra(TerminalExecutionService.EXTRA_QEMU_INSTALL_MESSAGE).orEmpty()
                    input.isEnabled = true
                    appendLine(if (success) message else "NEXORA Runtime preparation failed: $message")
                    if (success) appendLine("The independent NEXORA userspace is built separately.")
                    updateRuntimeStatus()
                    promptLabel.text = prompt
                    input.requestFocus()
                }
                TerminalExecutionService.ACTION_QEMU_SERIAL_OUTPUT ->
                    appendText(intent.getStringExtra(TerminalExecutionService.EXTRA_QEMU_SERIAL_TEXT).orEmpty())
                TerminalExecutionService.ACTION_QEMU_VM_STARTED -> {
                    qemuVmActive = true
                    input.isEnabled = true
                    appendLine("QEMU VM process is active. Serial terminal input is connected.")
                    promptLabel.text = prompt
                    input.requestFocus()
                }
                TerminalExecutionService.ACTION_QEMU_VM_STOPPED -> {
                    qemuVmActive = false
                    input.isEnabled = true
                    val code = intent.getIntExtra(TerminalExecutionService.EXTRA_QEMU_VM_EXIT, 0)
                    appendLine("QEMU VM is stopped (exit $code).")
                    promptLabel.text = prompt
                    input.requestFocus()
                }
            }
        }
    }

    private val supabaseAuth by lazy { SupabaseAuth(this) }
    private val preferences by lazy { getSharedPreferences("nexora", MODE_PRIVATE) }
    private val ubuntu by lazy { ProotUbuntuRuntime(this) }
    private var guestInput: ((String) -> Unit)? = null
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun focusTerminalInput() {
        if (!input.isEnabled || isDestroyed || isFinishing) return
        input.requestFocus()
        input.post {
            if (input.hasWindowFocus() && input.hasFocus() && input.isEnabled) {
                val keyboard = getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                keyboard?.restartInput(input)
                keyboard?.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && guestInput != null) focusTerminalInput()
    }

    private fun startDefaultTerminal() {
        if (BuildConfig.FLAVOR != "standard" || !preferences.getBoolean("autoUbuntu", true)) return
        if (ubuntu.isInstalled()) {
            ubuntuCommand("login")
        } else if ("arm64-v8a" in Build.SUPPORTED_ABIS &&
            !preferences.getBoolean("ubuntuOffered", false)) {
            preferences.edit().putBoolean("ubuntuOffered", true).apply()
            AlertDialog.Builder(this)
                .setTitle("Ubuntu 24.04 ARM64")
                .setMessage("Download Ubuntu Base and open Bash on startup? Reserve at least 700 MB. You can install later with install-ubuntu.")
                .setPositiveButton("Install Ubuntu") { _, _ -> ubuntuCommand("install") }
                .setNegativeButton("Use NMR", null)
                .show()
        } else appendLine("NMR recovery • Ubuntu unavailable. Try install-ubuntu or startup nmr.")
    }

    private var session = 0
    private fun ubuntuCommand(action: String) {
        if (BuildConfig.FLAVOR != "standard") {
            appendLine("Ubuntu requires the standard ARM64 APK.")
            return
        }
        fun output(text: String) = runOnUiThread { appendLine(text) }
        fun ready() = runOnUiThread {
            guestInput = null
            input.text.clear()
            input.hint = ""
            promptLabel.text = prompt
            input.isEnabled = true
            input.requestFocus()
        }
        when (action) {
            "status" -> appendLine(if (ubuntu.isInstalled()) "Ubuntu installed" else "Ubuntu unavailable. Run install-ubuntu.")
            "install" -> {
                input.isEnabled = false
                ubuntu.install(::output) { success, message, _ ->
                    runOnUiThread {
                        if (!isDestroyed && !isFinishing) {
                            appendLine(message)
                            if (success && preferences.getBoolean("autoUbuntu", true)) ubuntuCommand("login")
                            else ready()
                        }
                    }
                }
            }
            "login" -> {
                input.isEnabled = false
                val id = ++session
                appendLine("Opening Ubuntu… exit returns to NMR. :nmr stops a stuck session.")
                var started = false
                val timeout = Runnable {
                    if (id == session && !started && !isDestroyed) {
                        session++
                        ubuntu.stop()
                        appendLine("Ubuntu startup timed out. NMR recovery active.")
                        ready()
                    }
                }
                input.postDelayed(timeout, 30000L)
                ubuntu.execute({ chunk -> runOnUiThread {
                    if (id == session && !isDestroyed) appendText(chunk)
                } }, { send -> runOnUiThread {
                    if (id == session && !isDestroyed) {
                        started = true
                        input.removeCallbacks(timeout)
                        guestInput = send
                        promptLabel.text = "Ubuntu › "
                        input.hint = "Escribe un comando"
                        input.isEnabled = true
                        focusTerminalInput()
                    }
                } }, { code -> runOnUiThread {
                    input.removeCallbacks(timeout)
                    if (id == session && !isDestroyed) {
                        appendLine("\nUbuntu ended ($code). NMR active. Use startup nmr to disable automatic login.")
                        ready()
                    }
                } })
            }
            else -> appendLine("Usage: ubuntu [install|status|login]")
        }
    }

    private val prompt: String
        get() = "$username@$hostname:${displayPath()}$ "

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        linuxRuntime = LinuxRuntimeFactory.create(this)
        nexoraRuntime = NexoraMobileRuntime(this)
        runtimeUid = preferences.getInt("ubuntu_uid", 10000)
        username = preferences.getString("ubuntu_username", "user") ?: "user"
        hostname = preferences.getString("ubuntu_hostname", "nexora") ?: "nexora"
        workingDirectory = preferences.getString("working_directory", nexoraRuntime.home.absolutePath)
            ?.let(::File)
            ?.takeIf { isInsideWorkspace(it) && it.isDirectory }
            ?: nexoraRuntime.home

        buildInterface()
        if (BuildConfig.ACCOUNT_FEATURE) {
            handleAuthDeepLink(intent?.data)
            supabaseAuth.refreshIfNeeded { result ->
                result.onSuccess { account -> if (account != null) appendLine("NEXORA account: $account") }
                    .onFailure { appendLine("NEXORA account session expired. Sign in again.") }
            }
        }
        if (BuildConfig.QEMU_FEATURE && Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7401)
        }
        printWelcome()
        startDefaultTerminal()
    }

    private fun buildInterface() {
        // Keep the command prompt above Android's navigation bar and on-screen keyboard.
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        // Pure TTY presentation: no toolbar, drawer, cards, shortcut rail, or action buttons.
        val terminal = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF000000.toInt())
            setPadding(dp(8), dp(8), dp(8), dp(6))
            isFocusableInTouchMode = true
            // Android 15 edge-to-edge can draw behind the three-button/gesture navigation area.
            setOnApplyWindowInsetsListener { view, insets ->
                val bottomInset = if (Build.VERSION.SDK_INT >= 30) {
                    maxOf(
                        insets.getInsets(WindowInsets.Type.navigationBars()).bottom,
                        insets.getInsets(WindowInsets.Type.ime()).bottom
                    )
                } else {
                    @Suppress("DEPRECATION")
                    insets.systemWindowInsetBottom
                }
                view.setPadding(dp(8), dp(8), dp(8), dp(6) + bottomInset)
                insets
            }
        }

        output = TextView(this).apply {
            textSize = 14f
            typeface = Typeface.create("monospace", Typeface.NORMAL)
            setTextColor(0xFFE0E0E0.toInt())
            setTextIsSelectable(true)
            setLineSpacing(0f, 1.05f)
            setPadding(dp(2), dp(2), dp(2), dp(8))
        }
        scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = true
            setBackgroundColor(0xFF000000.toInt())
            addView(output, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        terminal.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        val commandLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setBackgroundColor(0xFF000000.toInt())
        }
        promptLabel = TextView(this).apply {
            text = prompt
            textSize = 13f
            typeface = Typeface.create("monospace", Typeface.BOLD)
            setTextColor(0xFF55FF55.toInt())
            isSingleLine = true
        }
        commandLine.addView(promptLabel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        promptLabel.maxWidth = resources.displayMetrics.widthPixels / 2

        input = EditText(this).apply {
            setSingleLine(true)
            textSize = 14f
            typeface = Typeface.create("monospace", Typeface.NORMAL)
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF666666.toInt())
            hint = ""
            // Show a Go/Enter action on Android keyboards and keep the terminal in-place.
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setBackgroundColor(0x00000000)
            setPadding(dp(4), 0, 0, 0)
            isFocusable = true
            isFocusableInTouchMode = true
            setOnEditorActionListener { _, actionId, _ ->
                val enter = actionId == EditorInfo.IME_ACTION_GO ||
                    actionId == EditorInfo.IME_ACTION_DONE ||
                    actionId == EditorInfo.IME_ACTION_SEND
                if (enter) {
                    submitCommand()
                    true
                } else false
            }
            setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_ENTER -> {
                        submitCommand()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (commandHistory.isNotEmpty()) {
                            historyIndex = (historyIndex - 1).coerceAtLeast(0)
                            setText(commandHistory[historyIndex])
                            setSelection(text.length)
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        historyIndex = (historyIndex + 1).coerceAtMost(commandHistory.size)
                        setText(commandHistory.getOrNull(historyIndex).orEmpty())
                        setSelection(text.length)
                        true
                    }
                    KeyEvent.KEYCODE_ESCAPE -> { text.clear(); true }
                    else -> false
                }
            }
        }
        commandLine.addView(input, LinearLayout.LayoutParams(0, dp(48), 1f))

        output.setOnClickListener { focusTerminalInput() }
        promptLabel.setOnClickListener { focusTerminalInput() }
        commandLine.setOnClickListener { focusTerminalInput() }

        // Touch-accessible PC-style terminal keys; the Android keyboard remains available too.
        val keyStrip = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setFillViewport(false)
            setBackgroundColor(0xFF080808.toInt())
        }
        val keyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(3), 0, dp(3))
        }
        listOf("ESC", "TAB", "CTRL+C", "CTRL", "ALT", "↑", "↓", "←", "→", "HOME", "END", "ENTER").forEach { key ->
            val keyView = TextView(this).apply {
                text = key
                textSize = 12f
                typeface = Typeface.create("monospace", Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(0xFFB8D8B8.toInt())
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    setColor(0xFF182018.toInt())
                    cornerRadius = dp(5).toFloat()
                    setStroke(dp(1), 0xFF355535.toInt())
                }
                isFocusable = true
                isClickable = true
                setOnClickListener {
                    if (key == "ENTER") submitCommand() else handleShortcut(key)
                }
            }
            val keyParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)
            ).apply { marginEnd = dp(5) }
            keyRow.addView(keyView, keyParams)
        }
        keyStrip.addView(keyRow)
        terminal.addView(keyStrip, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
        ))
        terminal.addView(commandLine)
        setContentView(terminal)
        terminal.requestApplyInsets()
        updateRuntimeStatus()
        updateFolderStatus()
    }

    /** Opens the secondary controls without shrinking the terminal workspace. */
    private fun openSideMenu() {
        val decor = window.decorView as? ViewGroup ?: return
        val existing = decor.findViewWithTag<View>("nexora_side_menu")
        if (existing != null) {
            decor.removeView(existing)
            return
        }

        val overlay = FrameLayout(this).apply { tag = "nexora_side_menu" }
        val scrim = View(this).apply {
            setBackgroundColor(0x99030A14.toInt())
            isClickable = true
            setOnClickListener { decor.removeView(overlay) }
        }
        overlay.addView(scrim, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(22), dp(18), dp(18))
            background = roundedBackground(intArrayOf(0xFF142238.toInt(), 0xFF0B1422.toInt()), 0)
            elevation = dp(16).toFloat()
        }
        val panelParams = FrameLayout.LayoutParams(
            minOf(dp(310), (resources.displayMetrics.widthPixels * 0.84f).toInt()),
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.START
        )
        overlay.addView(panel, panelParams)

        panel.addView(TextView(this).apply {
            text = "NEXORA"
            textSize = 24f
            letterSpacing = 0.08f
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            setTextColor(0xFFEAF5FF.toInt())
        })
        panel.addView(TextView(this).apply {
            text = "WORKSPACE & SETTINGS"
            textSize = 9f
            letterSpacing = 0.15f
            setTextColor(0xFF7DD3FC.toInt())
            setPadding(0, dp(3), 0, dp(18))
        })

        if (BuildConfig.ACCOUNT_FEATURE) {
            val authHeading = TextView(this).apply {
                text = "NEXORA ACCOUNT"
                textSize = 9f
                letterSpacing = 0.14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(0xFF8295B3.toInt())
                setPadding(dp(2), dp(2), 0, dp(8))
            }
            panel.addView(authHeading)
    
            val accountLabel = TextView(this).apply {
                text = supabaseAuth.accountLabel()?.let { "●  $it" } ?: "○  Not signed in"
                textSize = 11f
                setTextColor(0xFFE1EDFC.toInt())
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = roundedBackground(intArrayOf(0xFF101A2A.toInt(), 0xFF101A2A.toInt()), 12)
            }
            panel.addView(accountLabel)
    
            val githubLogin = makeActionButton("⌘  CONTINUE WITH GITHUB", 0xFFFFFFFF.toInt(), 0xFF26364E.toInt(), false) {
                decor.removeView(overlay)
                startProviderLogin("github")
            }
            val githubParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(43))
            githubParams.topMargin = dp(7)
            panel.addView(githubLogin, githubParams)
    
            val signOut = makeActionButton("SIGN OUT", 0xFFFECACA.toInt(), 0xFF3B202B.toInt(), false) {
                decor.removeView(overlay)
                supabaseAuth.signOut { result ->
                    result.onSuccess {
                        appendLine("Signed out from NEXORA.")
                        Toast.makeText(this, "Session closed", Toast.LENGTH_SHORT).show()
                    }.onFailure { error ->
                        appendLine("Sign-out notice: ${error.message}")
                    }
                }
            }
            val signOutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38))
            signOutParams.topMargin = dp(7)
            panel.addView(signOut, signOutParams)
        }

        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = roundedBackground(intArrayOf(0xFF193858.toInt(), 0xFF17243D.toInt()), 16)
        }
        hero.addView(TextView(this).apply {
            text = "YOUR NATIVE NEXORA ENVIRONMENT"
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFF7DD3FC.toInt())
        })
        hero.addView(TextView(this).apply {
            text = "NEXORA Mobile Runtime"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFFF3F8FF.toInt())
            setPadding(0, dp(5), 0, dp(3))
        })
        hero.addView(TextView(this).apply {
            text = "A native Android runtime with its own shell, workspace and NPK package manager. No Termux dependency."
            textSize = 11f
            setTextColor(0xFFB6C8E2.toInt())
        })
        panel.addView(hero)

        if (BuildConfig.QEMU_FEATURE) {
            val install = makeActionButton("↓  INSTALL OPTIONAL UBUNTU VM", 0xFF06243A.toInt(), 0xFF38BDF8.toInt(), true) {
                decor.removeView(overlay)
                installUbuntuRuntime()
            }
            val installParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46))
            installParams.topMargin = dp(14)
            panel.addView(install, installParams)
    
            val status = makeActionButton("◉  CHECK UBUNTU STATUS", 0xFFD5E7FF.toInt(), 0xFF263B5A.toInt(), false) {
                appendLine(if (linuxRuntime.isInstalled()) "Ubuntu 24.04: installed and ready." else "Ubuntu 24.04: not installed.")
                updateRuntimeStatus()
                decor.removeView(overlay)
            }
            val statusParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44))
            statusParams.topMargin = dp(8)
            panel.addView(status, statusParams)
        }

        val section = TextView(this).apply {
            text = "CONNECTIONS"
            textSize = 9f
            letterSpacing = 0.14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFF8295B3.toInt())
            setPadding(dp(2), dp(22), 0, dp(8))
        }
        panel.addView(section)

        val runtimeCard = makeInfoCard("NEXORA MOBILE RUNTIME", "●  ACTIVE", 0xFF7DD3FC.toInt())
        runtimeStatus = runtimeCard.second
        panel.addView(runtimeCard.first, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(70)))
        val storageCard = makeInfoCard("ANDROID STORAGE", if (preferences.getString("android_tree_uri", null) != null) "●  Connected" else "○  Not connected", 0xFFC4B5FD.toInt())
        folderStatus = storageCard.second
        val storageParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(70))
        storageParams.topMargin = dp(8)
        panel.addView(storageCard.first, storageParams)

        val storage = makeActionButton("📁  CONNECT ANDROID FOLDER", 0xFFE0D7FF.toInt(), 0xFF28264A.toInt(), false) {
            decor.removeView(overlay)
            openAndroidFolderPicker()
        }
        val storageActionParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(43))
        storageActionParams.topMargin = dp(10)
        panel.addView(storage, storageActionParams)

        val importPackage = makeActionButton("📦  IMPORT NPK PACKAGE", 0xFFD9F99D.toInt(), 0xFF203627.toInt(), false) {
            decor.removeView(overlay)
            openNpkPicker()
        }
        val importParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(43))
        importParams.topMargin = dp(8)
        panel.addView(importPackage, importParams)

        val help = makeActionButton("⌨  COMMAND HELP", 0xFFBDEBFF.toInt(), 0xFF18334A.toInt(), false) {
            appendLine("Commands: help, runtime, pkg list/install/info/remove, ls, cd, mkdir, touch, cat, echo, whoami, uname, env")
            decor.removeView(overlay)
        }
        val helpParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(43))
        helpParams.topMargin = dp(8)
        panel.addView(help, helpParams)

        val clear = makeActionButton("✦  CLEAR TERMINAL", 0xFFB8F7D4.toInt(), 0xFF17352F.toInt(), false) {
            output.text = ""
            decor.removeView(overlay)
        }
        val clearParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(43))
        clearParams.topMargin = dp(8)
        panel.addView(clear, clearParams)

        panel.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        panel.addView(TextView(this).apply {
            text = "NEXORA ANDROID  •  NATIVE MOBILE RUNTIME"
            textSize = 8f
            letterSpacing = 0.08f
            setTextColor(0xFF647A99.toInt())
            gravity = Gravity.CENTER
        })

        decor.addView(overlay, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    private fun startProviderLogin(provider: String) {
        if (!BuildConfig.ACCOUNT_FEATURE) {
            appendLine("NEXORA Accounts are not included in this build.")
            return
        }
        try {
            supabaseAuth.startOAuth(this, provider)
            appendLine("Opening $provider sign-in in your browser…")
        } catch (error: Exception) {
            appendLine("Could not start sign-in: ${error.message}")
            Toast.makeText(this, "Could not open sign-in", Toast.LENGTH_LONG).show()
        }
    }

    private fun handleAuthDeepLink(uri: Uri?) {
        if (!BuildConfig.ACCOUNT_FEATURE) return
        supabaseAuth.handleDeepLink(uri) { result ->
            result.onSuccess { account ->
                appendLine("NEXORA account connected: $account")
                Toast.makeText(this, "Signed in successfully", Toast.LENGTH_LONG).show()
            }.onFailure { error ->
                appendLine("Sign-in failed: ${error.message}")
                Toast.makeText(this, "Sign-in failed", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAuthDeepLink(intent?.data)
    }

    private fun roundedBackground(colors: IntArray, radius: Int): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
            cornerRadius = dp(radius).toFloat()
        }

    private fun makePill(label: String, foreground: Int, backgroundColor: Int): TextView =
        TextView(this).apply {
            text = label
            textSize = 9f
            letterSpacing = 0.05f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(foreground)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = roundedBackground(intArrayOf(backgroundColor, backgroundColor), 30)
        }

    private fun makeActionButton(
        label: String,
        foreground: Int,
        backgroundColor: Int,
        primary: Boolean,
        action: () -> Unit
    ): TextView = TextView(this).apply {
        text = label
        textSize = if (primary) 11f else 10f
        letterSpacing = 0.03f
        gravity = Gravity.CENTER
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(foreground)
        setPadding(dp(13), dp(8), dp(13), dp(8))
        background = roundedBackground(intArrayOf(backgroundColor, backgroundColor), 13)
        isClickable = true
        isFocusable = true
        setOnClickListener { action() }
    }

    private fun makeInfoCard(title: String, value: String, accent: Int): Pair<LinearLayout, TextView> {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(11), dp(10), dp(9))
            background = roundedBackground(intArrayOf(0xFF141F32.toInt(), 0xFF101A2A.toInt()), 15)
        }
        card.addView(TextView(this).apply {
            text = title
            textSize = 8f
            letterSpacing = 0.1f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFF8295B3.toInt())
        })
        val valueView = TextView(this).apply {
            text = value
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accent)
            setPadding(0, dp(8), 0, 0)
            maxLines = 1
        }
        card.addView(valueView)
        return card to valueView
    }

    private fun updateRuntimeStatus() {
        if (!::runtimeStatus.isInitialized) return
        runtimeStatus.text = "●  ACTIVE"
        runtimeStatus.setTextColor(0xFF86EFAC.toInt())
    }

    private fun updateFolderStatus() {
        if (!::folderStatus.isInitialized) return
        val connected = preferences.getString("android_tree_uri", null) != null
        folderStatus.text = if (connected) "●  Connected" else "○  Not connected"
    }

    private fun openAndroidFolderPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, 7402)
    }

    private fun handleRepositoryPackageCommand(arguments: String) {
        val tokens = arguments.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        val action = tokens.firstOrNull()?.lowercase(Locale.ROOT)
        when (action) {
            "list", "repo-list" -> {
                input.isEnabled = false
                Thread {
                    val result = runCatching { NpkRepositoryClient().listPackages() }
                    runOnUiThread {
                        result.onSuccess { packages ->
                            if (packages.isEmpty()) appendLine("NPK repository is online; no packages have been published yet.")
                            else packages.forEach { appendLine("${it.name} ${it.version} [${it.architecture}] — ${it.description}") }
                        }.onFailure { appendLine("NPK repository error: ${it.message}") }
                        input.isEnabled = true
                        promptLabel.text = prompt
                        input.requestFocus()
                    }
                }.start()
            }
            "installed" -> {
                val result = nexoraRuntime.execute("pkg list")
                result.lines.forEach(::appendLine)
            }
            "install" -> {
                val packagePath = tokens.getOrNull(1)
                if (packagePath == null) { appendLine("Usage: pkg install <packages-inbox/file.npk>"); return }
                val result = nexoraRuntime.execute("pkg install $packagePath")
                result.lines.forEach(::appendLine)
            }
            "remove", "uninstall" -> {
                val packageName = tokens.getOrNull(1)
                if (packageName == null) { appendLine("Usage: pkg remove <package-name>"); return }
                val result = nexoraRuntime.execute("pkg remove $packageName")
                result.lines.forEach(::appendLine)
            }
            "info", "repo-info" -> {
                val name = tokens.getOrNull(1)
                if (name == null) { appendLine("Usage: pkg info <package-name>"); return }
                input.isEnabled = false
                Thread {
                    val result = runCatching { NpkRepositoryClient().listPackages().filter { it.name == name } }
                    runOnUiThread {
                        result.onSuccess { entries ->
                            if (entries.isEmpty()) appendLine("Package not found: $name")
                            else entries.forEach { appendLine("${it.name} ${it.version}\n  ${it.description}\n  Architecture: ${it.architecture}\n  Size: ${it.size} bytes\n  SHA-256: ${it.sha256}") }
                        }.onFailure { appendLine("NPK repository error: ${it.message}") }
                        input.isEnabled = true
                        promptLabel.text = prompt
                        input.requestFocus()
                    }
                }.start()
            }
            "fetch", "download" -> {
                val name = tokens.getOrNull(1)
                val version = tokens.getOrNull(2)
                if (name == null) { appendLine("Usage: pkg fetch <package-name> [version]"); return }
                input.isEnabled = false
                appendLine("Downloading NPK metadata and verifying the package checksum...")
                Thread {
                    val result = runCatching {
                        val client = NpkRepositoryClient()
                        val entry = client.listPackages().filter { it.name == name }
                            .let { matches -> if (version == null) matches.maxByOrNull { it.version } else matches.firstOrNull { it.version == version } }
                            ?: error("package/version not found")
                        val inbox = File(nexoraRuntime.home, "packages-inbox").apply { mkdirs() }
                        client.download(entry, inbox)
                    }
                    runOnUiThread {
                        result.onSuccess { appendLine("Verified NPK downloaded to: ${it.absolutePath}") }
                            .onFailure { appendLine("NPK download failed: ${it.message}") }
                        input.isEnabled = true
                        promptLabel.text = prompt
                        input.requestFocus()
                    }
                }.start()
            }
            else -> appendLine("Usage: pkg list | pkg installed | pkg info <name> | pkg fetch <name> [version] | pkg install <file.npk> | pkg remove <name>")
        }
    }

    private fun openNpkPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivityForResult(intent, 7403)
    }

    private fun runLinuxCommand(command: String) {
        if (command.isBlank()) {
            appendLine("Usage: linux-exec /bin/busybox [arguments]")
            return
        }
        input.isEnabled = false
        appendLine("[NEXORA ELF host-mode] $command")
        linuxRuntime.execute(
            command = command,
            user = username,
            uid = runtimeUid,
            androidShared = null,
            line = { text -> runOnUiThread { appendLine(text) } },
            done = { code ->
                runOnUiThread {
                    appendLine("[NEXORA process exited: $code]")
                    input.isEnabled = true
                    promptLabel.text = prompt
                    input.requestFocus()
                }
            }
        )
    }

    private fun openRootfsPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/x-tar", "application/octet-stream"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivityForResult(intent, 7404)
    }

    @Deprecated("Use the Activity Result API in a future UI refactor")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 7402 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            val flags = data.flags and
                (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            contentResolver.takePersistableUriPermission(uri, flags)
            preferences.edit()
                .putString("android_tree_uri", uri.toString())
                .remove("android_tree_imported_uri")
                .apply()
            appendLine("Android folder selected. NEXORA Runtime will expose it through the Android folder bridge.")
            appendLine("Changes are synchronized after each command.")
            updateFolderStatus()
        } else if (requestCode == 7403 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            val displayName = (uri.lastPathSegment ?: "package.npk").substringAfterLast(':')
            val safeName = displayName.replace(Regex("[^A-Za-z0-9._+-]"), "_")
            if (!safeName.endsWith(".npk", ignoreCase = true)) {
                appendLine("NPK import cancelled: choose a .npk package archive.")
                return
            }
            try {
                val inbox = File(nexoraRuntime.home, "packages-inbox").apply { mkdirs() }
                val destination = File(inbox, safeName)
                val inputStream = contentResolver.openInputStream(uri) ?: error("could not open selected file")
                inputStream.use { input ->
                    FileOutputStream(destination).use { outputStream ->
                        val buffer = ByteArray(8192)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            require(total <= 64L * 1024L * 1024L) { "NPK archive exceeds the 64 MiB import limit" }
                            outputStream.write(buffer, 0, count)
                        }
                    }
                }
                appendLine("Imported package archive: $safeName")
                val result = nexoraRuntime.execute("pkg install packages-inbox/$safeName")
                result.lines.forEach(::appendLine)
            } catch (error: Exception) {
                appendLine("NPK import failed: ${error.message ?: "unknown error"}")
            }
        } else if (requestCode == 7404 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            input.isEnabled = false
            appendLine("Importing and validating the NEXORA AArch64/musl root filesystem...")
            Thread {
                val result = runCatching {
                    val source = contentResolver.openInputStream(uri) ?: error("could not open selected rootfs archive")
                    source.use { NexoraRootfsArchive.install(it, File(filesDir, "nexora-runtime")) }
                }
                runOnUiThread {
                    result.onSuccess {
                        appendLine("NEXORA rootfs installed and validated.")
                        appendLine("Archive: files/nexora-runtime/rootfs.tar")
                        appendLine("The Android ELF execution backend is still pending device-level validation.")
                        updateRuntimeStatus()
                    }.onFailure { error ->
                        appendLine("NEXORA rootfs import failed: ${error.message ?: "unknown error"}")
                    }
                    input.isEnabled = true
                    promptLabel.text = prompt
                    input.requestFocus()
                }
            }.start()
        }
    }

    override fun onStart() {
        super.onStart()
        if (terminalReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(TerminalExecutionService.ACTION_OUTPUT)
            addAction(TerminalExecutionService.ACTION_FINISHED)
            addAction(TerminalExecutionService.ACTION_QEMU_INSTALL_FINISHED)
            addAction(TerminalExecutionService.ACTION_QEMU_VM_STARTED)
            addAction(TerminalExecutionService.ACTION_QEMU_VM_STOPPED)
            addAction(TerminalExecutionService.ACTION_QEMU_SERIAL_OUTPUT)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(terminalReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(terminalReceiver, filter)
        }
        terminalReceiverRegistered = true
        startService(Intent(this, TerminalExecutionService::class.java).apply {
            action = TerminalExecutionService.ACTION_QUERY_QEMU_VM
        })
    }

    // Keep the receiver registered while the Activity is stopped so progress
    // output is not discarded merely because the user switches apps.
    override fun onStop() {
        super.onStop()
    }

    override fun onDestroy() {
        if (terminalReceiverRegistered) {
            unregisterReceiver(terminalReceiver)
            terminalReceiverRegistered = false
        }
        ubuntu.close()
        writer.shutdownNow()
        super.onDestroy()
    }

    private fun showUbuntuSetup() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(8), dp(22), 0)
        }
        fun field(hintText: String): EditText =
            EditText(this).apply {
                hint = hintText
                inputType = InputType.TYPE_CLASS_TEXT
                setSingleLine(true)
            }

        val userField = field("Username (e.g. cris)")
        val hostField = field("Hostname (e.g. nexora)")
        panel.addView(userField)
        panel.addView(hostField)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Configure NEXORA Runtime")
            .setMessage("Choose the Linux username and hostname for the NEXORA userspace.")
            .setView(panel)
            .setCancelable(false)
            .setPositiveButton("Create profile", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val user = userField.text.toString().trim().lowercase(Locale.ROOT)
                val host = hostField.text.toString().trim().lowercase(Locale.ROOT)
                when {
                    !Regex("^[a-z_][a-z0-9_-]{0,31}$").matches(user) ->
                        userField.error = "Use 1–32 chars: a-z, 0-9, _ or -"
                    !Regex("^[a-z0-9][a-z0-9-]{0,62}$").matches(host) ->
                        hostField.error = "Invalid hostname"
                    else -> {
                        preferences.edit()
                            .putString("ubuntu_username", user)
                            .putString("ubuntu_hostname", host)
                            .remove("ubuntu_password_enc")
                            .putBoolean("ubuntu_profile_configured", true)
                            .apply()
                        username = user
                        hostname = host
                        promptLabel.text = prompt
                        dialog.dismiss()
                        printWelcome()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun printWelcome() {
        output.text = ""
        appendLine("NEXORA 0.4.0 — ANDROID TTY")
        appendLine("NEXORA Mobile workspace: ACTIVE")
        appendLine("Home: ${nexoraRuntime.home.absolutePath}")
        appendLine("NPK repository client: READY (GitHub Releases + SHA-256)")
        appendLine("Pure TTY interface — no graphical desktop")
        appendLine("Your Terminal. Your Universe.")
        appendLine("")
        if (BuildConfig.QEMU_FEATURE) appendLine("Legacy guest VM (retired) (${if (linuxRuntime.isInstalled()) "PREPARED" else "NOT INSTALLED"})")
        appendLine("Type 'runtime' for runtime details or 'help' for commands.")
        promptLabel.text = prompt
        updateRuntimeStatus()
        updateFolderStatus()
        input.requestFocus()
    }

    private fun displayPath(): String =
        if (workingDirectory == filesDir) "~" else "~/${workingDirectory.relativeTo(filesDir).path}"

    private fun submitCommand() {
        if (!input.isEnabled) return
        guestInput?.let { send ->
            val raw = input.text.toString()
            input.text.clear()
            if (raw == ":nmr") {
                ubuntu.stop()
                return
            }
            writer.execute { send(if (raw == ":interrupt") "\u0003" else raw + "\n") }
            return
        }
        val line = input.text.toString().trim()
        input.text.clear()
        if (line.isEmpty()) return
        commandHistory.add(line)
        if (commandHistory.size > 300) commandHistory.removeAt(0)
        historyIndex = commandHistory.size
        appendLine("$prompt$line")

        val parts = line.split(Regex("\\s+"), limit = 2)
        val command = parts[0].lowercase(Locale.ROOT)
        val argument = parts.getOrNull(1).orEmpty()

        when (command) {
            "help" -> {
                appendLine("NEXORA TTY workspace: runtime, runtime-status, pwd, ls, cd, mkdir, touch, cat, echo, whoami, uname, env")
                appendLine("NPK: pkg list | pkg installed | pkg info <name> | pkg fetch <name> [version] | pkg install <file.npk> | pkg remove <name> | npk-import <local-file>")
                appendLine("Ubuntu ARM64: install-ubuntu | ubuntu-status | ubuntu | startup ubuntu | startup nmr | exit (inside Bash)")
                appendLine("TTY tools: npk-import, rootfs-import, folder-connect")
                appendLine("Linux ELF: linux-exec /bin/busybox [args] — native AArch64/musl host-mode launch.")
                appendLine("Host-mode is not chroot: absolute paths still refer to Android; device testing is required.")
            }
            "runtime-status" -> appendLine(if (linuxRuntime.isInstalled()) "NEXORA AArch64/musl rootfs: extracted. Android-linker ELF launcher: available for device testing (host-mode; no chroot isolation)." else "NEXORA AArch64/musl rootfs: not installed. Build the NEXORA Runtime workflow, then run rootfs-import.")
            "version" -> appendLine("NEXORA Android 0.4.0 — TTY / NMR / NPK")
            "clear", "cls" -> output.text = ""
            "npk-import" -> openNpkPicker()
            "pkg" -> handleRepositoryPackageCommand(argument)
            "repo" -> handleRepositoryPackageCommand(argument)
            "rootfs-import" -> openRootfsPicker()
            "linux-exec" -> runLinuxCommand(argument)
            "folder-connect" -> openAndroidFolderPicker()
            "startup" -> {
                if (BuildConfig.FLAVOR == "standard" && argument in listOf("ubuntu", "nmr")) {
                    preferences.edit().putBoolean("autoUbuntu", argument == "ubuntu").apply()
                    appendLine("Next startup: $argument")
                    if (argument == "ubuntu" && !ubuntu.isInstalled()) appendLine("Run install-ubuntu first.")
                } else appendLine("Usage (standard): startup ubuntu | startup nmr")
            }
            "install-ubuntu" -> ubuntuCommand("install")
            "ubuntu-status" -> ubuntuCommand("status")
            "ubuntu" -> ubuntuCommand(argument.ifBlank { "login" })
            "nexora" -> when (argument) {
                "install ubuntu" -> ubuntuCommand("install")
                "login ubuntu" -> ubuntuCommand("login")
                else -> appendLine("Usage: nexora install ubuntu | nexora login ubuntu")
            }
            "qemu-install" -> if (BuildConfig.QEMU_FEATURE) installUbuntuRuntime() else appendLine("Use install-ubuntu for PRoot.")
            "qemu-check" -> if (BuildConfig.QEMU_FEATURE) checkQemuRuntime() else appendLine("Guest VM support is retired. NEXORA Runtime is built independently.")
            "qemu-start" -> if (BuildConfig.QEMU_FEATURE) startQemuVm() else appendLine("Guest VM support is retired. NEXORA Runtime is built independently.")
            "qemu-stop" -> if (BuildConfig.QEMU_FEATURE) stopQemuVm() else appendLine("Guest VM support is retired. NEXORA Runtime is built independently.")
            "qemu-status" -> if (BuildConfig.QEMU_FEATURE) {
                val diskReady = File(filesDir, "qemu/vm/ubuntu-24.04-arm64.qcow2").isFile
                val seedReady = File(filesDir, "qemu/vm/cidata.img").isFile
                val qemuReady = File(filesDir, "qemu/arm64-v8a/qemu-system-aarch64").isFile
                val firmwareReady = File(filesDir, "qemu/firmware/aavmf/AAVMF_CODE.fd").isFile
                appendLine("QEMU VM: ${if (qemuVmActive) "RUNNING" else "STOPPED"}")
                appendLine("QEMU Android binary: ${if (qemuReady) "installed" else "missing"}")
                appendLine("ARM64 UEFI firmware: ${if (firmwareReady) "installed" else "missing"}")
                appendLine("Ubuntu ARM64 disk: ${if (diskReady) "prepared" else "not installed"}")
                appendLine("NoCloud first-boot seed: ${if (seedReady) "prepared" else "missing"}")
            }
            "exit", "logout" -> if (BuildConfig.QEMU_FEATURE && qemuVmActive) stopQemuVm()
                else appendLine("NEXORA native runtime remains available.")
            "guest" -> if (BuildConfig.QEMU_FEATURE) {
                if (qemuVmActive) sendQemuInput(argument)
                else appendLine("Optional Guest VM support is retired. NEXORA Runtime runs without a guest distribution.")
            } else appendLine("Guest VM support is retired. NEXORA Runtime is built independently.")
            else -> {
                if (line.trimStart().startsWith("npk login") ||
                    line.trimStart().startsWith("npk publish") ||
                    line.trimStart().startsWith("npk logout")) {
                    input.isEnabled = false
                    Thread {
                        val result = runCatching { nexoraRuntime.execute(line) }
                        runOnUiThread {
                            result.onSuccess { it.lines.forEach(::appendLine) }
                                .onFailure { appendLine("NPK error: ${it.message}") }
                            input.isEnabled = true
                            promptLabel.text = prompt
                            input.requestFocus()
                        }
                    }.start()
                } else {
                    val result = nexoraRuntime.execute(line)
                    result.lines.forEach(::appendLine)
                }
            }
        }
        promptLabel.text = prompt
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun startQemuVm() {
        if (qemuVmActive) {
            appendLine("QEMU Ubuntu VM is already running.")
            return
        }
        val disk = File(filesDir, "qemu/vm/ubuntu-24.04-arm64.qcow2")
        val seed = File(filesDir, "qemu/vm/cidata.img")
        if (!disk.isFile || !seed.isFile) {
            appendLine("QEMU Ubuntu VM is not prepared. Run qemu-install first.")
            return
        }
        input.isEnabled = false
        appendLine("Starting Ubuntu ARM64 under QEMU TCG (offline mode; guest networking is not built yet)…")
        val serviceIntent = Intent(this, TerminalExecutionService::class.java).apply {
            action = TerminalExecutionService.ACTION_START_QEMU_VM
        }
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent)
            else startService(serviceIntent)
        } catch (error: Exception) {
            input.isEnabled = true
            appendLine("Could not start QEMU: ${error.message}")
        }
    }

    private fun stopQemuVm() {
        if (!qemuVmActive) {
            appendLine("QEMU Ubuntu VM is not running.")
            return
        }
        appendLine("Requesting Ubuntu VM shutdown…")
        startService(Intent(this, TerminalExecutionService::class.java).apply {
            action = TerminalExecutionService.ACTION_STOP_QEMU_VM
        })
    }

    private fun sendQemuInput(command: String) {
        sendQemuSerial("$command\n")
    }

    private fun sendQemuSerial(text: String) {
        try {
            startService(Intent(this, TerminalExecutionService::class.java).apply {
                action = TerminalExecutionService.ACTION_QEMU_VM_INPUT
                putExtra(TerminalExecutionService.EXTRA_QEMU_INPUT, text)
            })
        } catch (error: Exception) {
            appendLine("Could not send input to QEMU: ${error.message}")
        }
    }

    /** Verifies the packaged Android QEMU executable without starting a guest VM. */
    private fun checkQemuRuntime() {
        input.isEnabled = false
        appendLine("Checking standalone QEMU for Android ARM64…")
        Thread {
            val result = runCatching {
                val installer = QemuBinaryInstaller(this)
                val installed = installer.installFromAssets()
                installer.smokeTest(installed)
            }
            runOnUiThread {
                result.onSuccess { version ->
                    appendLine("QEMU Android runtime: VERIFIED")
                    appendLine(version)
                    appendLine("The executable and its Android shared libraries start correctly.")
                    appendLine("QEMU is verified. Run install-ubuntu to prepare Ubuntu, then qemu-start.")
                }.onFailure { error ->
                    appendLine("QEMU runtime check failed: ${error.message ?: "unknown error"}")
                }
                input.isEnabled = true
                promptLabel.text = prompt
                input.requestFocus()
            }
        }.start()
    }

    private fun installUbuntuRuntime() {
        if (linuxRuntime.isInstalled()) {
            appendLine("QEMU Ubuntu VM is already prepared. Run qemu-start.")
            return
        }
        appendLine("Starting QEMU installation and Ubuntu 24.04 ARM64 preparation…")
        appendLine("The first setup downloads the official Ubuntu cloud image; keep enough free storage.")
        input.isEnabled = false
        val serviceIntent = Intent(this, TerminalExecutionService::class.java).apply {
            action = TerminalExecutionService.ACTION_PREPARE_QEMU_UBUNTU
            putExtra(TerminalExecutionService.EXTRA_USERNAME, username)
            putExtra(TerminalExecutionService.EXTRA_HOSTNAME, hostname)
        }
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent)
            else startService(serviceIntent)
        } catch (error: Exception) {
            input.isEnabled = true
            appendLine("Could not start QEMU installer: ${error.message}")
        }
    }

    private fun handleShortcut(key: String) {
        if (qemuVmActive) {
            when (key) {
                "ESC" -> sendQemuSerial("\u001B")
                "TAB" -> sendQemuSerial("\t")
                "←" -> sendQemuSerial("\u001B[D")
                "→" -> sendQemuSerial("\u001B[C")
                "↑" -> sendQemuSerial("\u001B[A")
                "↓" -> sendQemuSerial("\u001B[B")
                "HOME" -> sendQemuSerial("\u001B[H")
                "END" -> sendQemuSerial("\u001B[F")
                "Ctrl+C" -> sendQemuSerial("\u0003")
                "CTRL", "ALT" -> Toast.makeText(this, "Use Ctrl+C to interrupt the running command.", Toast.LENGTH_SHORT).show()
                else -> insertText(key)
            }
            input.requestFocus()
            return
        }
        when (key) {
            "ESC" -> Unit
            "TAB" -> insertText("    ")
            "CTRL" -> Toast.makeText(this, "Choose a Ctrl shortcut such as Ctrl+C.", Toast.LENGTH_SHORT).show()
            "ALT" -> Unit
            "←" -> moveCursor(-1)
            "→" -> moveCursor(1)
            "↑" -> {
                if (commandHistory.isNotEmpty()) {
                    historyIndex = (historyIndex - 1).coerceAtLeast(0)
                    input.setText(commandHistory[historyIndex])
                    input.setSelection(input.text.length)
                }
            }
            "↓" -> {
                historyIndex = (historyIndex + 1).coerceAtMost(commandHistory.size)
                input.setText(commandHistory.getOrNull(historyIndex).orEmpty())
                input.setSelection(input.text.length)
            }
            "HOME" -> input.setSelection(0)
            "END" -> input.setSelection(input.text.length)
            "CTRL+C", "Ctrl+C" -> {
                guestInput?.let { send -> writer.execute { send("\u0003") } }
                input.text.clear()
                appendLine("^C")
            }
            else -> insertText(key)
        }
        input.requestFocus()
    }

    private fun insertText(value: String) {
        val start = input.selectionStart.coerceAtLeast(0)
        val end = input.selectionEnd.coerceAtLeast(0)
        input.text.replace(minOf(start, end), maxOf(start, end), value)
    }

    private fun moveCursor(delta: Int) {
        val current = input.selectionStart.coerceAtLeast(0)
        input.setSelection((current + delta).coerceIn(0, input.text.length))
    }

    private fun listFiles(argument: String) {
        val target = resolvePath(argument.ifBlank { "." })
        if (target == null) {
            appendLine("nex: path is outside the NEXORA workspace")
            return
        }
        if (!target.isDirectory) {
            appendLine("nex: not a directory: ${target.name}")
            return
        }
        val entries = target.listFiles()?.sortedBy { it.name.lowercase(Locale.ROOT) }
        if (entries.isNullOrEmpty()) appendLine("(empty)")
        else entries.forEach { appendLine(it.name + if (it.isDirectory) "/" else "") }
    }

    private fun changeDirectory(argument: String) {
        val target = if (argument.isBlank() || argument == "~") filesDir else resolvePath(argument)
        if (target == null || !target.isDirectory) {
            appendLine("nex: directory not found inside NEXORA workspace")
            return
        }
        workingDirectory = target
        preferences.edit().putString("working_directory", workingDirectory.absolutePath).apply()
        promptLabel.text = prompt
    }

    private fun resolvePath(path: String): File? = try {
        File(workingDirectory, path).canonicalFile.takeIf { isInsideWorkspace(it) }
    } catch (_: Exception) {
        null
    }

    private fun isInsideWorkspace(file: File): Boolean = try {
        val candidate = file.canonicalPath
        val root = filesDir.canonicalPath
        candidate == root || candidate.startsWith(root + File.separator)
    } catch (_: Exception) {
        false
    }

    private fun appendLine(value: String) {
        appendText("$value\n")
    }

    private fun appendText(value: String) {
        output.append(value)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
