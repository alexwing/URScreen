package com.alexwing.urscreen

import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.alexwing.urscreen.ui.ConnectionState
import com.alexwing.urscreen.ui.HardwareKeys
import com.alexwing.urscreen.ui.ViewerScreen
import com.alexwing.urscreen.ui.ViewerViewModel

class MainActivity : ComponentActivity() {
    private val viewModel: ViewerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Pantalla completa: sin barras del sistema, para que los controles puedan ir pegados arriba.
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        viewModel.autoConnect() // prueba lo guardado: si es correcto, entra directamente al escritorio
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface { ViewerScreen(viewModel) }
            }
        }
    }

    /**
     * Un teclado Bluetooth escribe en el PC remoto solo con sesión abierta. Fuera de sesión (formulario de conexión)
     * o con cualquier otra tecla, el evento sigue su camino normal.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val fisico = (event.source and InputDevice.SOURCE_KEYBOARD) != 0 && event.device?.isVirtual != true
        val enSesion = viewModel.state.value is ConnectionState.Connected
        val name = HardwareKeys.nameFor(event.scanCode, event.keyCode)
        if (!fisico || !enSesion || name == null) return super.dispatchKeyEvent(event)

        when (event.action) {
            // Windows repite la tecla sola mientras está pulsada: los repetidos del sistema se consumen sin reenviar.
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) viewModel.keyDown(name)
            KeyEvent.ACTION_UP -> viewModel.keyUp(name)
            else -> return super.dispatchKeyEvent(event)
        }
        return true
    }
}
