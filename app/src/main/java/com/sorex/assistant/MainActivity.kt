package com.sorex.assistant

import android.os.Bundle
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

                Spacer(Modifier.height(30.dp))

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = Color(0xFF192443)
                    ),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Column(Modifier.padding(18.dp)) {
                        Text("COMING FIRST", color = Color.White,
                            fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Voice commands • App launching • Phone calls • Alarms • Reminders",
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
