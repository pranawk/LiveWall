package com.test.livewall

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.test.livewall.ui.theme.LiveWallTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            LiveWallTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    WallpaperSetupScreen(
                        onApplyWallpaper = { launchWallpaperPicker() }
                    )
                }
            }
        }
    }

    private fun launchWallpaperPicker() {
        try {
            val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).apply {
                putExtra(
                    WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                    ComponentName(this@MainActivity, LockOnlyWallpaperService::class.java)
                )
            }
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Unable to open wallpaper settings: ${e.localizedMessage}",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WallpaperSetupScreen(onApplyWallpaper: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var isVideoSaved by remember {
        mutableStateOf(File(context.filesDir, LockOnlyWallpaperService.LOCK_VIDEO_FILE).let { it.exists() && it.length() > 0 })
    }
    var isImageSaved by remember {
        mutableStateOf(File(context.filesDir, LockOnlyWallpaperService.HOME_IMAGE_FILE).let { it.exists() && it.length() > 0 })
    }

    var isCopyingVideo by remember { mutableStateOf(false) }
    var isCopyingImage by remember { mutableStateOf(false) }

    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let {
            isCopyingVideo = true
            scope.launch(Dispatchers.IO) {
                val destFile = File(context.filesDir, LockOnlyWallpaperService.LOCK_VIDEO_FILE)
                val success = copyUriToFile(context, uri, destFile)
                withContext(Dispatchers.Main) {
                    isCopyingVideo = false
                    isVideoSaved = success
                    if (success) {
                        context.sendBroadcast(Intent(LockOnlyWallpaperService.ACTION_RELOAD_MEDIA))
                        Toast.makeText(context, "Lock video saved successfully!", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "Failed to save lock video", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let {
            isCopyingImage = true
            scope.launch(Dispatchers.IO) {
                val destFile = File(context.filesDir, LockOnlyWallpaperService.HOME_IMAGE_FILE)
                val success = copyUriToFile(context, uri, destFile)
                withContext(Dispatchers.Main) {
                    isCopyingImage = false
                    isImageSaved = success
                    if (success) {
                        context.sendBroadcast(Intent(LockOnlyWallpaperService.ACTION_RELOAD_MEDIA))
                        Toast.makeText(context, "Home image saved successfully!", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "Failed to save home image", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Lock-Only Live Wallpaper") }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Instruction Note Card
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "IMPORTANT INSTRUCTION",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        text = "Android restricts live wallpapers to either 'Home screen' or 'Home and lock screen'. " +
                                "To simulate a lock-screen-only live wallpaper, please select 'Home and lock screen' when applying! " +
                                "The app will render your video on the lock screen and your static image on the home screen automatically.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }

            // Lock Screen Video Section
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Lock Screen Video",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleLarge
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (isCopyingVideo) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp))
                            Text("Saving video...")
                        } else if (isVideoSaved) {
                            Text(
                                text = "✓ lock_video.mp4 exists in storage",
                                color = Color(0xFF2E7D32),
                                fontWeight = FontWeight.SemiBold
                            )
                        } else {
                            Text(
                                text = "✗ No lock video selected",
                                color = MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    Button(
                        onClick = { videoPickerLauncher.launch("video/*") },
                        enabled = !isCopyingVideo,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Pick Lock Screen Video")
                    }
                }
            }

            // Home Screen Image Section
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Home Screen Image",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleLarge
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (isCopyingImage) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp))
                            Text("Saving image...")
                        } else if (isImageSaved) {
                            Text(
                                text = "✓ home_image.jpg exists in storage",
                                color = Color(0xFF2E7D32),
                                fontWeight = FontWeight.SemiBold
                            )
                        } else {
                            Text(
                                text = "✗ No home image selected",
                                color = MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    Button(
                        onClick = { imagePickerLauncher.launch("image/*") },
                        enabled = !isCopyingImage,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Pick Home Screen Image")
                    }
                }
            }

            Spacer(modifier = Modifier.weight(1f, fill = false))

            // Apply Wallpaper Button
            Button(
                onClick = onApplyWallpaper,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary
                ),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(
                    text = "Apply Live Wallpaper",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

private fun copyUriToFile(context: Context, uri: Uri, outputFile: File): Boolean {
    return try {
        context.contentResolver.openInputStream(uri)?.use { inputStream ->
            FileOutputStream(outputFile).use { outputStream ->
                inputStream.copyTo(outputStream)
            }
        }
        outputFile.exists() && outputFile.length() > 0
    } catch (e: Exception) {
        e.printStackTrace()
        false
    }
}
