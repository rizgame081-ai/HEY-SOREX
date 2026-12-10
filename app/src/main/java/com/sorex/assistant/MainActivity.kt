package com.sorex.assistant

import android.os.Bundle

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.app.role.RoleManager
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

private val Navy = Color(0xFF100D24)
private val Blue = Color(0xFF8C7CFF)
private val Purple = Color(0xFFE58BCB)

@Composable
fun SorexApp() {
    val context = LocalContext.current
    val preferences = remember(context) {
        context.getSharedPreferences("sorex_preferences", 0)
    }
    val voicePreference = remember(preferences) {
        mutableStateOf(preferences.getString("voice_gender", "female") ?: "female")
    }

    val listening = remember { mutableStateOf(false) }

    val roleManager = remember(context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.getSystemService(RoleManager::class.java)
        } else null
    }

    val assistantSelected = remember {
        mutableStateOf(
            roleManager?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        )
    }

    val assistantStatus = remember { mutableStateOf("") }

    val assistantRoleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        assistantSelected.value =
            roleManager?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true

        assistantStatus.value = if (assistantSelected.value) {
            "HEY SOREX is now your default assistant."
        } else {
            "Android did not change the default assistant."
        }
    }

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

    val phoneStatePermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        startListening()
    }

    val contactsPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) !=
            PackageManager.PERMISSION_GRANTED) {
            phoneStatePermission.launch(Manifest.permission.READ_PHONE_STATE)
        } else {
            startListening()
        }
    }

    val callPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted &&
            context.checkSelfPermission(Manifest.permission.READ_CONTACTS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            contactsPermission.launch(Manifest.permission.READ_CONTACTS)
        } else if (granted &&
            context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            phoneStatePermission.launch(Manifest.permission.READ_PHONE_STATE)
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

                context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) !=
                    PackageManager.PERMISSION_GRANTED ->
                    phoneStatePermission.launch(Manifest.permission.READ_PHONE_STATE)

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

                context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) !=
                    PackageManager.PERMISSION_GRANTED ->
                    phoneStatePermission.launch(Manifest.permission.READ_PHONE_STATE)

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
                            listOf(Navy, Color(0xFF292044), Color(0xFF17152D))
                        )
                    )
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(30.dp))

                Text(
                    "HEY SOREX ✨",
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
                        .size(160.dp)
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFFFFA8D5), Blue, Color(0xFF7BD8FF))
                            ),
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

                Spacer(Modifier.height(14.dp))

                Button(
                    onClick = {
                        val manager = roleManager

                        when {
                            manager == null -> {
                                assistantStatus.value =
                                    "Assistant selection is unavailable on this Android version."
                            }

                            !manager.isRoleAvailable(RoleManager.ROLE_ASSISTANT) -> {
                                assistantStatus.value =
                                    "Your phone does not expose the default assistant option."
                            }

                            manager.isRoleHeld(RoleManager.ROLE_ASSISTANT) -> {
                                assistantSelected.value = true
                                assistantStatus.value =
                                    "HEY SOREX is already your default assistant."
                            }

                            else -> {
                                assistantRoleLauncher.launch(
                                    manager.createRequestRoleIntent(
                                        RoleManager.ROLE_ASSISTANT
                                    )
                                )
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Purple
                    )
                ) {
                    Text(
                        if (assistantSelected.value) "DEFAULT ASSISTANT ACTIVE"
                        else "MAKE HEY SOREX DEFAULT ASSISTANT",
                        fontWeight = FontWeight.Bold
                    )
                }

                if (assistantStatus.value.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        assistantStatus.value,
                        color = Color(0xFFB7C4E0),
                        fontSize = 12.sp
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

                        Spacer(Modifier.height(14.dp))
                        Text(
                            "VOICE STYLE",
                            color = Color(0xFFFFC6E5),
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = {
                                    preferences.edit().putString("voice_gender", "female").apply()
                                    voicePreference.value = "female"
                                },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (voicePreference.value == "female") Purple else Color(0xFF403653)
                                )
                            ) {
                                Text("FEMALE")
                            }
                            Button(
                                onClick = {
                                    preferences.edit().putString("voice_gender", "male").apply()
                                    voicePreference.value = "male"
                                },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (voicePreference.value == "male") Blue else Color(0xFF403653)
                                )
                            ) {
                                Text("MALE")
                            }
                        }
                        Text(
                            "Uses an installed matching voice when available; otherwise adjusts pitch.",
                            color = Color(0xFFD2C5E8),
                            fontSize = 11.sp,
                            lineHeight = 16.sp
                        )
                        Spacer(Modifier.height(14.dp))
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
