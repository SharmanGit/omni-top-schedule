package ru.topacademy.omni

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.topacademy.omni.domain.util.AppIntegrityChecker
import ru.topacademy.omni.ui.MainViewModel
import ru.topacademy.omni.ui.screens.LoginScreen
import ru.topacademy.omni.ui.screens.MainScreen
import ru.topacademy.omni.ui.theme.OmniTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (!AppIntegrityChecker.isValidSignature(this)) {
            setContent {
                OmniTheme(isDark = true) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(28.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "Неподтверждённая сборка",
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "Подпись этого APK не совпадает с оригинальной. Для безопасности данных установите официальную версию.",
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(24.dp))
                            Button(onClick = {
                                try {
                                    startActivity(
                                        Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse("https://github.com/SharmanGit/omni-top-schedule/releases/latest")
                                        )
                                    )
                                } catch (_: Exception) {}
                            }) {
                                Text("Скачать оригинал")
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            TextButton(onClick = { finishAffinity() }) {
                                Text("Закрыть")
                            }
                        }
                    }
                }
            }
            return
        }

        ru.topacademy.omni.worker.ScheduleSyncWorker.schedule(this)
        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            OmniTheme(isDark = uiState.isDarkTheme) {
                if (uiState.isLoggedIn) {
                    MainScreen(viewModel = viewModel, uiState = uiState)
                } else {
                    LoginScreen(
                        isLoading = uiState.isLoading,
                        errorMessage = uiState.loginError,
                        onLoginClick = { username, password ->
                            viewModel.login(username, password)
                        }
                    )
                }
            }
        }
    }
}
