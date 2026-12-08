package com.sorex.assistant

import android.os.Bundle

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            SorexApp()
        }
    }
}

private val Navy = Color(0xFF080D20)
private val Blue = Color(0xFF367BFF)
private val Purple = Color(0xFF8755FF)

@Composable
fun SorexApp() {
    val context = LocalContext.current
    val listening = remember { mutableStateOf(false) }

    val startListening: () -> Unit = {
        val intent = Intent(context, WakeWordService::class.java).apply {
            action = WakeWordService.ACTION_START
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
        listening.value = true
    }

    val contactsPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        startListening()
    }

    val callPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted &&
            context.checkSelfPermission(Manifest.permission.READ_CONTACTS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            contactsPermission.launch(Manifest.permission.READ_CONTACTS)
        } else {
            startListening()
        }
    }

    val cameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            when {
                context.checkSelfPermission(Manifest.permission.CALL_PHONE) !=
                    PackageManager.PERMISSION_GRANTED ->
                    callPermission.launch(Manifest.permission.CALL_PHONE)

                context.checkSelfPermission(Manifest.permission.READ_CONTACTS) !=
                    PackageManager.PERMISSION_GRANTED ->
                    contactsPermission.launch(Manifest.permission.READ_CONTACTS)

                else -> startListening()
            }
        }
    }

    val microphonePermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            when {
                context.checkSelfPermission(Manifest.permission.CAMERA) !=
                    PackageManager.PERMISSION_GRANTED ->
                    cameraPermission.launch(Manifest.permission.CAMERA)

                context.checkSelfPermission(Manifest.permission.CALL_PHONE) !=
                    PackageManager.PERMISSION_GRANTED ->
                    callPermission.launch(Manifest.permission.CALL_PHONE)

                context.checkSelfPermission(Manifest.permission.READ_CONTACTS) !=
                    PackageManager.PERMISSION_GRANTED ->
                    contactsPermission.launch(Manifest.permission.READ_CONTACTS)

                else -> startListening()
            }
        }
    }


    MaterialTheme {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Navy
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(Navy, Color(0xFF111A3A), Navy)
                        )
                    )
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(30.dp))

                Text(
                    "HEY SOREX",
                    color = Color.White,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    "YOUR PERSONAL OFFLINE ASSISTANT",
                    color = Color(0xFF9BAED5),
                    fontSize = 11.sp,
                    letterSpacing = 2.sp
                )

                Spacer(Modifier.weight(1f))

                Box(
                    modifier = Modifier
                        .size(190.dp)
                        .background(
                            Brush.linearGradient(listOf(Blue, Purple)),
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(164.dp)
                            .background(Color(0xFF111A38), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("S", color = Color.White, fontSize = 76.sp,
                            fontWeight = FontWeight.Bold)
                    }
                }

                Spacer(Modifier.height(28.dp))

                Text(
                    "Hello! I'm SOREX.",
                    color = Color.White,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.SemiBold
                )

                Spacer(Modifier.height(8.dp))

                Text(
                    "Your assistant. Your phone. Your commands.",
                    color = Color(0xFFB7C4E0),
                    fontSize = 13.sp
                )

                Spacer(Modifier.height(24.dp))

                Text(
                    "OFFLINE MODE",
                    color = Color(0xFF62E6B0),
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp
                )

                Spacer(Modifier.height(16.dp))

                Text(
                    if (listening.value) "● MICROPHONE LISTENING • HEY SOREX"
                    else "WAKE WORD LISTENER OFF",
                    color = if (listening.value) Color(0xFF62E6B0)
                    else Color(0xFF9BAED5),
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    fontSize = 12.sp
                )

                Spacer(Modifier.height(10.dp))

                Button(
                    onClick = {
                        if (listening.value) {
                            context.stopService(
                                Intent(context, WakeWordService::class.java)
                            )
                            listening.value = false
                        } else if (
                            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                            == PackageManager.PERMISSION_GRANTED
                        ) {
                            when {
                                context.checkSelfPermission(Manifest.permission.CAMERA) !=
                                    PackageManager.PERMISSION_GRANTED ->
                                    cameraPermission.launch(Manifest.permission.CAMERA)

                                context.checkSelfPermission(Manifest.permission.CALL_PHONE) !=
                                    PackageManager.PERMISSION_GRANTED ->
                                    callPermission.launch(Manifest.permission.CALL_PHONE)

                                context.checkSelfPermission(Manifest.permission.READ_CONTACTS) !=
                                    PackageManager.PERMISSION_GRANTED ->
                                    contactsPermission.launch(Manifest.permission.READ_CONTACTS)

                                else -> startListening()
                            }
                        } else {
                            microphonePermission.launch(
                                Manifest.permission.RECORD_AUDIO
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (listening.value)
                            Color(0xFFB84050) else Blue
                    )
                ) {
                    Text(
                        if (listening.value) "STOP LISTENING"
                        else "START LISTENING",
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(Modifier.height(18.dp))

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = Color(0xFF192443)
                    ),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Column(Modifier.padding(18.dp)) {
                        Text("COMMAND CENTRE", color = Color.White,
                            fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Try: turn on my flashlight, open camera, open Wi-Fi settings, " +
                            "open Bluetooth settings, brightness settings, phone info, " +
                            "call followed by a name, set alarm, or remind me to…",
                            color = Color(0xFFB7C4E0),
                            fontSize = 14.sp,
                            lineHeight = 22.sp
                        )
                    }
                }

                Spacer(Modifier.weight(1f))

                Text(
                    "BUILT FOR YOU  •  WORKS WITHOUT INTERNET",
                    color = Color(0xFF7184AC),
                    fontSize = 10.sp,
                    letterSpacing = 1.sp
                )
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}
