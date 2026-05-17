package com.example.notessync

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.FileProvider
import com.example.notessync.ui.theme.NotesSyncTheme
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import kotlin.math.roundToInt
import android.media.ExifInterface
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.ui.graphics.graphicsLayer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import android.media.MediaRecorder
import androidx.compose.foundation.gestures.detectTapGestures
import android.app.Application
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import coil.compose.AsyncImage

class VoiceRecorder(private val context: android.content.Context) {
    private var recorder: MediaRecorder? = null
    var outputFile: File? = null

    fun start() {
        outputFile = File(context.cacheDir, "audio_${System.currentTimeMillis()}.mp4")
        recorder = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        recorder?.apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setOutputFile(outputFile?.absolutePath)
            try {
                prepare()
                start()
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    fun stop() {
        try { recorder?.stop() } catch (e: Exception) { }
        recorder?.release()
        recorder = null
    }
}

fun loadCorrectOrientationBitmap(context: android.content.Context, pathOrUri: String, maxDimension: Int = 2048): Bitmap? {
    return ImageUtils.decodeSampledBitmap(context, pathOrUri, maxDimension)
}

// --- WhatsApp Dark Theme Colors ---
val WaBackground = Color(0xFF0B141A)
val WaAppBar = Color(0xFF202C33)
val WaBubbleSent = Color(0xFF005C4B)
val WaBubbleReceived = Color(0xFF202C33)
val WaText = Color(0xFFE9EDEF)
val WaTextMuted = Color(0xFF8696A0)
val WaAccent = Color(0xFF00A884)
val WaReplyLine = Color(0xFF00A884)
val WaReplyBg = Color(0xFF025144)

enum class AppState { TODO_LIST, LOGIN, CHAT_LIST, SECURE_CHAT }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        val prefs = getSharedPreferences("VaultPrefs", Context.MODE_PRIVATE)
        
        setContent {
            NotesSyncTheme {
                var currentScreen by remember { mutableStateOf(AppState.TODO_LIST) }
                var myUsername by remember { mutableStateOf(prefs.getString("myId", "") ?: "") }
                var partnerUsername by remember { mutableStateOf("") }
                
                val context = LocalContext.current
                val application = context.applicationContext as android.app.Application
                val chatViewModel = remember { ChatViewModel(application) }
                
                val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
                LaunchedEffect(Unit) {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                        permissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    }
                }

                LaunchedEffect(myUsername) {
                    if (myUsername.isNotBlank()) {
                        chatViewModel.startGlobalConnection(myUsername)
                    }
                }

                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    when (currentScreen) {
                        AppState.TODO_LIST -> FakeToDoScreen(
                            onSecretCodeEntered = { 
                                if (myUsername.isEmpty()) currentScreen = AppState.LOGIN else currentScreen = AppState.CHAT_LIST
                            }
                        )
                        AppState.LOGIN -> VaultLoginScreen(
                            onLogin = { me ->
                                prefs.edit().putString("myId", me).apply()
                                myUsername = me
                                currentScreen = AppState.CHAT_LIST
                            }
                        )
                        AppState.CHAT_LIST -> ChatListScreen(
                            myUsername = myUsername,
                            onChatSelected = { partner ->
                                partnerUsername = partner
                                currentScreen = AppState.SECURE_CHAT
                            }
                        )
                        AppState.SECURE_CHAT -> SecureChatScreen(
                            viewModel = chatViewModel, 
                            partnerUsername = partnerUsername,
                            onBack = { 
                                chatViewModel.exitChat()
                                currentScreen = AppState.CHAT_LIST 
                            }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FakeToDoScreen(onSecretCodeEntered: () -> Unit) {
    var inputText by remember { mutableStateOf("") }
    val secretPin = "3011"
    val fakeTasks = listOf("Cardio", "Meditate for 5 Mins", "Read Book")

    Scaffold(
        topBar = { TopAppBar(title = { Text("My Tasks") }) }
    ) { paddingValues ->
        Column(modifier = Modifier.fillMaxSize().padding(paddingValues).imePadding()) {
            LazyColumn(modifier = Modifier.weight(1f)) {
                items(fakeTasks) { task ->
                    Row(modifier = Modifier.fillMaxWidth().padding(16.dp)) { Text(task) }
                    HorizontalDivider()
                }
            }
            Row(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                OutlinedTextField(
                    value = inputText, onValueChange = { inputText = it },
                    modifier = Modifier.weight(1f), singleLine = true
                )
                Spacer(modifier = Modifier.width(8.dp))
                FloatingActionButton(onClick = {
                    if (inputText == secretPin) { onSecretCodeEntered(); inputText = "" }
                }) { Text("+") }
            }
        }
    }
}

@Composable
fun VaultLoginScreen(onLogin: (String) -> Unit) {
    var me by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxSize().background(WaBackground).padding(32.dp).imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("🔒 Vault Setup", color = WaText, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(32.dp))
        
        OutlinedTextField(
            value = me, onValueChange = { me = it },
            label = { Text("Choose your Username", color = WaTextMuted) },
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = WaText, unfocusedTextColor = WaText,
                focusedBorderColor = WaAccent, unfocusedBorderColor = WaAppBar
            ),
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(32.dp))
        
        Button(
            onClick = { if (me.isNotBlank()) onLogin(me) },
            colors = ButtonDefaults.buttonColors(containerColor = WaAccent),
            modifier = Modifier.fillMaxWidth().height(50.dp)
        ) {
            Text("Enter Vault", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChatListScreen(myUsername: String, onChatSelected: (String) -> Unit) {
    val context = LocalContext.current
    var showNewChatDialog by remember { mutableStateOf(false) }
    var partners by remember { mutableStateOf(listOf<String>()) }
    var chatToDelete by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        val prefs = context.getSharedPreferences("VaultPrefs", Context.MODE_PRIVATE)
        val partnersJson = prefs.getString("partners_list", "[]") ?: "[]"
        val type = object : TypeToken<List<String>>() {}.type
        partners = Gson().fromJson(partnersJson, type)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { 
                    Column {
                        Text("Vault Chats", color = WaText, fontWeight = FontWeight.Bold)
                        Text("Your ID: $myUsername", color = WaAccent, fontSize = 12.sp)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = WaAppBar)
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showNewChatDialog = true }, containerColor = WaAccent) {
                Text("💬", fontSize = 24.sp)
            }
        }
    ) { paddingValues ->
        Column(modifier = Modifier.fillMaxSize().background(WaBackground).padding(paddingValues)) {
            if (partners.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("No chats yet. Tap the bubble to start one.", color = WaTextMuted)
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(partners) { partner ->
                        Row(
                            modifier = Modifier.fillMaxWidth().combinedClickable(
                                onClick = { onChatSelected(partner) },
                                onLongClick = { chatToDelete = partner }
                            ).padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(modifier = Modifier.size(50.dp).background(Color.DarkGray, CircleShape), contentAlignment = Alignment.Center) {
                                Text(partner.take(1).uppercase(), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            }
                            Spacer(modifier = Modifier.width(16.dp))
                            Text(partner, color = WaText, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        }
                        HorizontalDivider(color = WaAppBar)
                    }
                }
            }
        }
    }

    if (chatToDelete != null) {
        AlertDialog(
            onDismissRequest = { chatToDelete = null },
            title = { Text("Delete Chat", color = WaText) },
            text = { Text("Are you sure you want to completely delete all messages with $chatToDelete?", color = WaTextMuted) },
            containerColor = WaAppBar,
            confirmButton = {
                TextButton(onClick = {
                    val prefs = context.getSharedPreferences("VaultPrefs", Context.MODE_PRIVATE)
                    val newPartners = partners.filter { it != chatToDelete }
                    prefs.edit()
                        .putString("partners_list", Gson().toJson(newPartners))
                        .remove("history_$chatToDelete")
                        .apply()
                    partners = newPartners
                    chatToDelete = null
                }) { Text("Delete", color = Color.Red) }
            },
            dismissButton = {
                TextButton(onClick = { chatToDelete = null }) { Text("Cancel", color = WaAccent) }
            }
        )
    }

    if (showNewChatDialog) {
        var newPartner by remember { mutableStateOf("") }
        Dialog(onDismissRequest = { showNewChatDialog = false }) {
            Box(modifier = Modifier.fillMaxWidth().background(WaAppBar, RoundedCornerShape(16.dp)).padding(24.dp)) {
                Column {
                    Text("New Secure Chat", color = WaText, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(16.dp))
                    OutlinedTextField(
                        value = newPartner, onValueChange = { newPartner = it },
                        label = { Text("Partner's Username", color = WaTextMuted) },
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = WaText, unfocusedTextColor = WaText),
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { showNewChatDialog = false }) { Text("Cancel", color = WaTextMuted) }
                        Button(
                            onClick = { 
                                if (newPartner.isNotBlank()) {
                                    showNewChatDialog = false
                                    onChatSelected(newPartner)
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = WaAccent)
                        ) { Text("Start") }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SecureChatScreen(viewModel: ChatViewModel, partnerUsername: String, onBack: () -> Unit) {
    val context = LocalContext.current
    var messageText by remember { mutableStateOf("") }

    var previewUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var selectedMediaMode by remember { mutableStateOf("NORMAL") }
    
    var selectedMessageForAction by remember { mutableStateOf<ChatMessage?>(null) }
    var showCamera by remember { mutableStateOf(false) }
    var showStickerPicker by remember { mutableStateOf(false) }
    var replyingToMessage by remember { mutableStateOf<ChatMessage?>(null) }

    androidx.activity.compose.BackHandler(onBack = onBack)

    val listState = rememberLazyListState()
    var showTray by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel.messages.size) {
        if (viewModel.messages.isNotEmpty()) {
            listState.animateScrollToItem(viewModel.messages.size - 1)
        }
    }

    var isPickingCustomSticker by remember { mutableStateOf(false) }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
        onResult = { uri ->
            if (uri != null) {
                if (isPickingCustomSticker) {
                    viewModel.uploadEncryptedMedia(context, uri, "STICKER", "image")
                    isPickingCustomSticker = false
                    showStickerPicker = false
                } else {
                    previewUri = uri
                    selectedMediaMode = "NORMAL"
                }
            } else {
                isPickingCustomSticker = false
            }
        }
    )

    var cameraUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
        onResult = { success ->
            if (success && cameraUri != null) {
                previewUri = cameraUri
                selectedMediaMode = "NORMAL"
            }
        }
    )

    val takeVideoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CaptureVideo(),
        onResult = { success ->
            if (success && cameraUri != null) {
                previewUri = cameraUri
                selectedMediaMode = "NORMAL"
            }
        }
    )

    LaunchedEffect(Unit) { viewModel.startChat(context, viewModel.myId, partnerUsername) }

    DisposableEffect(Unit) {
        onDispose { viewModel.exitChat() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { 
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onBack) { Text("⬅️", fontSize = 20.sp) }
                        Box(modifier = Modifier.size(40.dp).background(Color.Gray, CircleShape), contentAlignment = Alignment.Center) {
                            Text(partnerUsername.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold)
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(partnerUsername, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            if (viewModel.isPartnerTyping) {
                                Text("typing...", color = WaAccent, fontSize = 12.sp, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = WaAppBar, titleContentColor = WaText)
            )
        }
    ) { paddingValues ->
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.fillMaxSize().background(WaBackground).padding(paddingValues).imePadding()
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                ) {
                    items(viewModel.messages) { msg ->
                        val isMe = msg.from == viewModel.myId
                        val isSystem = msg.from == "System"
                        
                        var offsetX by remember { mutableStateOf(0f) }
                        val animatedOffsetX by animateFloatAsState(targetValue = offsetX)

                        Box(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            if (animatedOffsetX > 30f && !isSystem) {
                                Box(
                                    modifier = Modifier.align(Alignment.CenterStart).padding(start = 16.dp).alpha(minOf(animatedOffsetX / 100f, 1f))
                                ) {
                                    Box(modifier = Modifier.size(36.dp).background(WaAppBar, CircleShape), contentAlignment = Alignment.Center) {
                                        Text("↩️", fontSize = 16.sp)
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .offset { IntOffset(animatedOffsetX.roundToInt(), 0) }
                                    .pointerInput(Unit) {
                                        if (isSystem || msg.isDeleted) return@pointerInput
                                        detectHorizontalDragGestures(
                                            onDragEnd = {
                                                if (offsetX > 120f) replyingToMessage = msg
                                                offsetX = 0f
                                            },
                                            onDragCancel = { offsetX = 0f },
                                            onHorizontalDrag = { _, dragAmount ->
                                                if (offsetX + dragAmount >= 0) { 
                                                    offsetX += dragAmount
                                                    if (offsetX > 200f) offsetX = 200f
                                                }
                                            }
                                        )
                                    },
                                horizontalArrangement = if (isSystem) Arrangement.Center else if (isMe) Arrangement.End else Arrangement.Start
                            ) {
                                val isEmojiSticker = !msg.isMedia && msg.content.startsWith("[STICKER]")
                                val isMediaSticker = msg.isMedia && msg.mediaMode == "STICKER"
                                val isAnySticker = isEmojiSticker || isMediaSticker

                                Box(
                                    modifier = Modifier
                                        .background(
                                            color = if (isAnySticker) Color.Transparent else if (isSystem) WaAppBar else if (isMe) WaBubbleSent else WaBubbleReceived,
                                            shape = if (isSystem) RoundedCornerShape(8.dp) else if (isMe) RoundedCornerShape(12.dp, 0.dp, 12.dp, 12.dp) else RoundedCornerShape(0.dp, 12.dp, 12.dp, 12.dp)
                                        )
                                        .combinedClickable(
                                            onClick = { 
                                                if (!msg.isDeleted && msg.isMedia && msg.mediaMode != "STICKER") {
                                                    viewModel.handleMediaClick(context, msg) 
                                                }
                                            },
                                            onLongClick = {
                                                if (!isSystem && !msg.isDeleted) {
                                                    selectedMessageForAction = msg
                                                }
                                            }
                                        )
                                        .padding(horizontal = if (isAnySticker) 0.dp else 12.dp, vertical = if (isAnySticker) 0.dp else 8.dp)
                                        .widthIn(max = 280.dp)
                                ) {
                                    Column {
                                        if (isSystem) {
                                            Text(msg.content, color = WaTextMuted, style = MaterialTheme.typography.bodySmall)
                                        } else {
                                            if (!isMe) {
                                                Text(msg.from, color = WaAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                                Spacer(modifier = Modifier.height(2.dp))
                                            }
                                            
                                            if (msg.replySender != null && !msg.isDeleted) {
                                                Row(modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp).background(WaReplyBg, RoundedCornerShape(8.dp))) {
                                                    Box(modifier = Modifier.width(4.dp).height(40.dp).background(WaReplyLine, RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp)))
                                                    Column(modifier = Modifier.padding(6.dp)) {
                                                        Text(msg.replySender!!, color = WaAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                                        Text(msg.replyContent ?: "", color = WaText, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    }
                                                }
                                            }
                                            
                                            if (msg.isDeleted) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Text("🚫", fontSize = 14.sp)
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text("This message was deleted", color = WaTextMuted, style = MaterialTheme.typography.bodyMedium)
                                                }
                                            } else if (msg.isMedia) {
                                                val mediaIcon = if (msg.mediaType == "video") "🎥 Video" else "📷 Photo"
                                                if (msg.isDestroyed) {
                                                    Text("🚫 Opened", color = WaTextMuted, style = MaterialTheme.typography.bodyMedium)
                                                } else if (msg.mediaMode == "VIEW_ONCE" || msg.mediaMode == "REPLAY") {
                                                    val modeIcon = if (msg.mediaMode == "VIEW_ONCE") "[ 1 ]" else "[ 🔁 ]"
                                                    if (isMe) {
                                                        Text("$mediaIcon $modeIcon", color = WaTextMuted, style = MaterialTheme.typography.bodyMedium)
                                                    } else {
                                                        if (msg.isDownloading) {
                                                            CircularProgressIndicator(color = WaAccent, modifier = Modifier.padding(8.dp).size(24.dp))
                                                        } else {
                                                            Row(
                                                                modifier = Modifier.padding(vertical = 8.dp),
                                                                verticalAlignment = Alignment.CenterVertically
                                                            ) {
                                                                Text("📥", fontSize = 24.sp)
                                                                Spacer(modifier = Modifier.width(8.dp))
                                                                val buttonText = if (msg.mediaMode == "REPLAY" && msg.viewCount == 1) "Replay $modeIcon" else "View $modeIcon"
                                                                Text(buttonText, color = WaAccent, fontWeight = FontWeight.Bold)
                                                            }
                                                        }
                                                    }
                                                } else {
                                                    if (msg.tempFilePath == null && !msg.isDownloading && msg.mediaMode == "STICKER") {
                                                        LaunchedEffect(msg.id) {
                                                            viewModel.handleMediaClick(context, msg)
                                                        }
                                                    }

                                                    if (msg.tempFilePath != null) {
                                                        if (msg.mediaType == "image") {
                                                            var bmp by remember(msg.tempFilePath) { mutableStateOf<Bitmap?>(null) }
                                                            LaunchedEffect(msg.tempFilePath) {
                                                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                                    bmp = loadCorrectOrientationBitmap(context, msg.tempFilePath!!)
                                                                }
                                                            }
                                                            if (bmp != null) {
                                                                val imgModifier = if (msg.mediaMode == "STICKER") {
                                                                    Modifier.sizeIn(maxWidth = 200.dp, maxHeight = 200.dp).padding(bottom = 4.dp)
                                                                } else {
                                                                    Modifier.fillMaxWidth().heightIn(max = 300.dp).padding(bottom = 4.dp)
                                                                }
                                                                Image(
                                                                    bitmap = bmp!!.asImageBitmap(), 
                                                                    contentDescription = "Media",
                                                                    modifier = imgModifier
                                                                )
                                                            }
                                                        } else if (msg.mediaType == "audio") {
                                                            Button(onClick = {
                                                                try {
                                                                    val mp = android.media.MediaPlayer()
                                                                    mp.setDataSource(msg.tempFilePath)
                                                                    mp.prepare()
                                                                    mp.start()
                                                                } catch (e: Exception) { e.printStackTrace() }
                                                            }, colors = ButtonDefaults.buttonColors(containerColor = WaAccent)) {
                                                                Text("▶ Play Voice Message", color = Color.White)
                                                            }
                                                        } else {
                                                            Button(onClick = { viewModel.viewingMessage = msg }, colors = ButtonDefaults.buttonColors(containerColor = WaAccent)) {
                                                                Text("▶ Play Video", color = Color.White)
                                                            }
                                                        }
                                                    } else {
                                                        if (msg.isDownloading) {
                                                            CircularProgressIndicator(color = WaAccent, modifier = Modifier.padding(8.dp).size(24.dp))
                                                        } else {
                                                            Text("⬇️ Download $mediaIcon", color = WaAccent, modifier = Modifier.padding(8.dp))
                                                        }
                                                    }
                                                }
                                            } else if (msg.content.startsWith("[STICKER]")) {
                                                val emoji = msg.content.removePrefix("[STICKER]")
                                                Text(emoji, fontSize = 64.sp)
                                            } else {
                                                Text(msg.content, color = WaText, fontSize = 15.sp)
                                            }

                                            val timeString = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(msg.timestamp))
                                            Row(modifier = Modifier.align(Alignment.End).padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Text(timeString, color = WaTextMuted, fontSize = 11.sp)
                                                if (isMe && !msg.isDeleted) {
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    if (msg.isSeen) {
                                                        Text("✓✓", color = Color(0xFF53bdeb), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                                    } else if (msg.isDelivered) {
                                                        Text("✓✓", color = WaTextMuted, fontSize = 14.sp)
                                                    } else {
                                                        Text("✓", color = WaTextMuted, fontSize = 14.sp)
                                                    }
                                                }
                                                if (msg.isEdited && !msg.isDeleted) {
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text("Edited", color = WaTextMuted, fontSize = 10.sp, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)
                                                }
                                            }
                                        }
                                    }
                                    
                                    if (msg.reaction != null) {
                                        Box(
                                            modifier = Modifier.align(Alignment.BottomEnd).offset(x = 12.dp, y = 12.dp).background(WaAppBar, CircleShape).padding(4.dp)
                                        ) { Text(msg.reaction!!, fontSize = 12.sp) }
                                    }
                                }
                            }
                        }
                    }
                }

                Column(modifier = Modifier.fillMaxWidth().background(WaBackground).padding(8.dp)) {
                    if (replyingToMessage != null) {
                        Row(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).background(WaAppBar, RoundedCornerShape(8.dp))) {
                            Box(modifier = Modifier.width(4.dp).height(50.dp).background(WaAccent, RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp)))
                            Column(modifier = Modifier.weight(1f).padding(8.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(replyingToMessage!!.from, color = WaAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    IconButton(onClick = { replyingToMessage = null }, modifier = Modifier.size(16.dp)) { Text("❌", fontSize = 10.sp) }
                                }
                                Text(replyingToMessage!!.content, color = WaText, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }

                    if (showStickerPicker) {
                        Column(modifier = Modifier.fillMaxWidth().height(250.dp).background(WaAppBar)) {
                            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("Stickers", color = WaText, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp))
                                Button(
                                    onClick = {
                                        isPickingCustomSticker = true
                                        photoPickerLauncher.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = WaAccent),
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    modifier = Modifier.height(32.dp)
                                ) {
                                    Text("➕ Custom", fontSize = 12.sp)
                                }
                            }
                            
                            val defaultStickers = listOf("😂", "😍", "👍", "🔥", "❤️", "🎉", "😢", "😡", "🤔", "🙌", "😎", "💯")
                            androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                                columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(4),
                                modifier = Modifier.fillMaxSize().padding(8.dp)
                            ) {
                                items(defaultStickers.size) { index ->
                                    Text(
                                        text = defaultStickers[index],
                                        fontSize = 40.sp,
                                        modifier = Modifier.padding(8.dp).clickable {
                                            viewModel.sendMessage("[STICKER]${defaultStickers[index]}", replyTo = replyingToMessage)
                                            replyingToMessage = null
                                            showStickerPicker = false
                                        },
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                    )
                                }
                                items(viewModel.savedStickers.size) { index ->
                                    val stickerUrl = viewModel.savedStickers[index]
                                    androidx.compose.foundation.layout.Box(
                                        modifier = Modifier.padding(8.dp).size(60.dp).clickable {
                                            viewModel.sendSavedSticker(stickerUrl, replyTo = replyingToMessage)
                                            replyingToMessage = null
                                            showStickerPicker = false
                                        }
                                    ) {
                                        StickerPreview(stickerUrl, viewModel)
                                    }
                                }
                            }
                        }
                    }

                    if (showTray) {
                        Row(modifier = Modifier.fillMaxWidth().background(WaAppBar).padding(16.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { 
                                showTray = false
                                photoPickerLauncher.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) 
                            }) {
                                Box(modifier = Modifier.size(50.dp).background(Color(0xFF7B52AB), CircleShape), contentAlignment = Alignment.Center) { Text("📎", fontSize = 24.sp) }
                                Text("Gallery", color = WaText, fontSize = 12.sp)
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { 
                                showTray = false
                                showCamera = true 
                            }) {
                                Box(modifier = Modifier.size(50.dp).background(Color(0xFFD3396D), CircleShape), contentAlignment = Alignment.Center) { Text("📷", fontSize = 24.sp) }
                                Text("Camera", color = WaText, fontSize = 12.sp)
                            }
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.Bottom) {
                        Row(
                            modifier = Modifier.weight(1f).background(WaAppBar, RoundedCornerShape(24.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = {
                                showStickerPicker = !showStickerPicker
                                showTray = false
                            }, modifier = Modifier.size(40.dp)) { Text("😀", fontSize = 20.sp) }
                            
                            IconButton(onClick = {
                                showTray = !showTray
                                showStickerPicker = false
                            }, modifier = Modifier.size(40.dp)) { Text("➕", fontSize = 20.sp) }
                            
                            TextField(
                                value = messageText, 
                                onValueChange = { 
                                    messageText = it
                                    if (it.isNotBlank()) viewModel.sendTyping()
                                },
                                modifier = Modifier.weight(1f),
                                placeholder = { Text("Message", color = WaTextMuted) },
                                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                    capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences
                                ),
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                                    cursorColor = WaAccent, focusedTextColor = WaText, unfocusedTextColor = WaText
                                )
                            )
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        val recordAudioLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
                            if (!isGranted) android.widget.Toast.makeText(context, "Microphone permission needed", android.widget.Toast.LENGTH_SHORT).show()
                        }

                        var isRecording by remember { mutableStateOf(false) }
                        val voiceRecorder = remember { VoiceRecorder(context) }

                        val infiniteTransition = rememberInfiniteTransition(label = "recording")
                        val pulseScale by infiniteTransition.animateFloat(
                            initialValue = 1f,
                            targetValue = 2f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(1000),
                                repeatMode = RepeatMode.Restart
                            ),
                            label = "pulse"
                        )
                        val pulseAlpha by infiniteTransition.animateFloat(
                            initialValue = 0.6f,
                            targetValue = 0f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(1000),
                                repeatMode = RepeatMode.Restart
                            ),
                            label = "alpha"
                        )

                        Box(contentAlignment = Alignment.Center) {
                            if (isRecording) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .graphicsLayer {
                                            scaleX = pulseScale
                                            scaleY = pulseScale
                                            alpha = pulseAlpha
                                        }
                                        .background(Color.Red, CircleShape)
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .background(if (isRecording) Color.Red else WaAccent, CircleShape)
                                    .clip(CircleShape)
                                    .then(
                                        if (messageText.isBlank()) {
                                            Modifier.pointerInput(Unit) {
                                                detectTapGestures(
                                                    onPress = {
                                                        if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                                            recordAudioLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
                                                            return@detectTapGestures
                                                        }
                                                        isRecording = true
                                                        voiceRecorder.start()
                                                        tryAwaitRelease()
                                                        isRecording = false
                                                        voiceRecorder.stop()
                                                        voiceRecorder.outputFile?.let { file ->
                                                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                                                            viewModel.uploadEncryptedMedia(context, uri, "NORMAL", "audio")
                                                        }
                                                    }
                                                )
                                            }
                                        } else {
                                            Modifier.clickable {
                                                viewModel.sendMessage(messageText, replyTo = replyingToMessage)
                                                messageText = ""
                                                replyingToMessage = null
                                            }
                                        }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(if (messageText.isBlank()) "🎤" else "➡️", fontSize = 20.sp, color = Color.White)
                            }
                        }
                    }
                }
            }

            var editingMessage by remember { mutableStateOf<ChatMessage?>(null) }

            if (selectedMessageForAction != null) {
                val msg = selectedMessageForAction!!
                ModalBottomSheet(onDismissRequest = { selectedMessageForAction = null }, containerColor = WaAppBar) {
                    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 32.dp)) {
                        Row(modifier = Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                            listOf("❤️", "😂", "😮", "😢", "👍", "👎").forEach { emoji ->
                                Box(
                                    modifier = Modifier.size(48.dp).background(WaBackground, CircleShape)
                                        .clickable { viewModel.reactToMessage(msg, emoji); selectedMessageForAction = null },
                                    contentAlignment = Alignment.Center
                                ) { Text(emoji, fontSize = 24.sp) }
                            }
                        }
                        HorizontalDivider(color = WaBackground)
                        
                        TextButton(
                            onClick = { viewModel.deleteForMe(msg); selectedMessageForAction = null },
                            modifier = Modifier.fillMaxWidth().padding(8.dp)
                        ) { Text("🗑️ Delete for me", color = WaText, fontSize = 18.sp) }

                        if (msg.isMedia && !msg.isDeleted && msg.tempFilePath != null) {
                            TextButton(
                                onClick = { viewModel.saveToGallery(context, msg); selectedMessageForAction = null },
                                modifier = Modifier.fillMaxWidth().padding(8.dp)
                            ) { Text("💾 Save to gallery", color = WaAccent, fontSize = 18.sp) }
                        }
                        
                        if (msg.from == viewModel.myId) {
                            if (!msg.isMedia && !msg.content.startsWith("[STICKER]")) {
                                TextButton(
                                    onClick = { editingMessage = msg; selectedMessageForAction = null },
                                    modifier = Modifier.fillMaxWidth().padding(8.dp)
                                ) { Text("✏️ Edit Message", color = WaText, fontSize = 18.sp) }
                            }
                            
                            TextButton(
                                onClick = { viewModel.deleteForEveryone(msg); selectedMessageForAction = null },
                                modifier = Modifier.fillMaxWidth().padding(8.dp)
                            ) { Text("🔥 Delete for everyone", color = Color.Red, fontSize = 18.sp) }
                        }
                    }
                }
            }

            if (previewUri != null) {
                Dialog(onDismissRequest = { previewUri = null }) {
                    Box(modifier = Modifier.fillMaxWidth().background(WaAppBar, RoundedCornerShape(16.dp)).padding(24.dp)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Send Media Securely", color = WaText, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            Spacer(modifier = Modifier.height(24.dp))
                            
                            val previewBmp = remember(previewUri) { loadCorrectOrientationBitmap(context, previewUri!!.toString(), maxDimension = 512) }
                            if (previewBmp != null) {
                                Image(
                                    bitmap = previewBmp.asImageBitmap(),
                                    contentDescription = "Preview",
                                    modifier = Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(8.dp))
                                )
                                Spacer(modifier = Modifier.height(24.dp))
                            } else if (previewUri.toString().contains(".mp4", ignoreCase = true)) {
                                Box(
                                    modifier = Modifier.fillMaxWidth().height(200.dp).background(Color.Black, RoundedCornerShape(8.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("🎥 Video Preview Ready", color = Color.White, fontWeight = FontWeight.Bold)
                                }
                                Spacer(modifier = Modifier.height(24.dp))
                            }
                            
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                                Button(
                                    onClick = { selectedMediaMode = "NORMAL" },
                                    colors = ButtonDefaults.buttonColors(containerColor = if (selectedMediaMode == "NORMAL") WaAccent else Color.Transparent, contentColor = if (selectedMediaMode == "NORMAL") Color.White else WaTextMuted),
                                    border = if (selectedMediaMode != "NORMAL") androidx.compose.foundation.BorderStroke(1.dp, WaTextMuted) else null
                                ) { Text("Normal") }
                                Button(
                                    onClick = { selectedMediaMode = "VIEW_ONCE" },
                                    colors = ButtonDefaults.buttonColors(containerColor = if (selectedMediaMode == "VIEW_ONCE") WaAccent else Color.Transparent, contentColor = if (selectedMediaMode == "VIEW_ONCE") Color.White else WaTextMuted),
                                    border = if (selectedMediaMode != "VIEW_ONCE") androidx.compose.foundation.BorderStroke(1.dp, WaTextMuted) else null
                                ) { Text("[ 1 ]") }
                                Button(
                                    onClick = { selectedMediaMode = "REPLAY" },
                                    colors = ButtonDefaults.buttonColors(containerColor = if (selectedMediaMode == "REPLAY") WaAccent else Color.Transparent, contentColor = if (selectedMediaMode == "REPLAY") Color.White else WaTextMuted),
                                    border = if (selectedMediaMode != "REPLAY") androidx.compose.foundation.BorderStroke(1.dp, WaTextMuted) else null
                                ) { Text("[ 🔁 ]") }
                            }
                            
                            Spacer(modifier = Modifier.height(32.dp))
                            Row {
                                OutlinedButton(onClick = { previewUri = null }, border = null, colors = ButtonDefaults.outlinedButtonColors(contentColor = WaTextMuted)) { Text("Cancel") }
                                Spacer(modifier = Modifier.width(16.dp))
                                Button(onClick = {
                                    viewModel.uploadEncryptedMedia(context, previewUri!!, selectedMediaMode)
                                    previewUri = null
                                }, colors = ButtonDefaults.buttonColors(containerColor = WaAccent)) { Text("Send") }
                            }
                        }
                    }
                }
            }

            viewModel.viewingMessage?.let { msg ->
                Dialog(
                    onDismissRequest = { viewModel.closeMedia() },
                    properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = if (msg.mediaMode == "VIEW_ONCE" || msg.mediaMode == "REPLAY") SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit)
                ) {
                    Box(modifier = Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                        if (msg.tempFilePath != null) {
                            if (msg.mediaType == "image") {
                                val bmp = remember(msg.tempFilePath) { loadCorrectOrientationBitmap(context, msg.tempFilePath!!) }
                                if (bmp != null) {
                                    var scale by remember { mutableStateOf(1f) }
                                    var offsetX by remember { mutableStateOf(0f) }
                                    var offsetY by remember { mutableStateOf(0f) }
                                    val state = rememberTransformableState { zoomChange, offsetChange, _ ->
                                        scale = (scale * zoomChange).coerceIn(1f, 5f)
                                        offsetX += offsetChange.x
                                        offsetY += offsetChange.y
                                    }
                                    
                                    Image(
                                        bitmap = bmp.asImageBitmap(), 
                                        contentDescription = "Media", 
                                        modifier = Modifier.fillMaxSize()
                                            .graphicsLayer(
                                                scaleX = scale,
                                                scaleY = scale,
                                                translationX = offsetX,
                                                translationY = offsetY
                                            )
                                            .transformable(state = state)
                                    )
                                } else {
                                    Text("Failed to load image.", color = Color.Red)
                                }
                            } else {
                                AndroidView(
                                    factory = { ctx ->
                                        VideoView(ctx).apply {
                                            setVideoPath(msg.tempFilePath)
                                            val mediaController = MediaController(ctx)
                                            mediaController.setAnchorView(this)
                                            setMediaController(mediaController)
                                            start()
                                        }
                                    },
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        } else {
                            CircularProgressIndicator(color = WaAccent)
                        }

                        IconButton(onClick = { viewModel.closeMedia() }, modifier = Modifier.align(Alignment.TopStart).padding(16.dp)) { Text("❌", fontSize = 24.sp) }
                        val indicatorText = when (msg.mediaMode) {
                            "VIEW_ONCE" -> "View Once [ 1 ]"
                            "REPLAY" -> "Replay Mode [ 🔁 ] - View ${msg.viewCount} of 2"
                            else -> "Encrypted Media"
                        }
                        Text(indicatorText, color = Color.White, modifier = Modifier.align(Alignment.TopCenter).padding(16.dp))
                    }
                }
            }

            if (editingMessage != null) {
                var editText by remember { mutableStateOf(editingMessage!!.content) }
                Dialog(onDismissRequest = { editingMessage = null }) {
                    Box(modifier = Modifier.fillMaxWidth().background(WaAppBar, RoundedCornerShape(16.dp)).padding(24.dp)) {
                        Column {
                            Text("Edit Message", color = WaText, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            Spacer(modifier = Modifier.height(16.dp))
                            OutlinedTextField(
                                value = editText,
                                onValueChange = { editText = it },
                                colors = OutlinedTextFieldDefaults.colors(focusedTextColor = WaText, unfocusedTextColor = WaText),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(24.dp))
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { editingMessage = null }) { Text("Cancel", color = WaTextMuted) }
                                Button(
                                    onClick = { 
                                        viewModel.editMessage(editingMessage!!, editText)
                                        editingMessage = null
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = WaAccent)
                                ) { Text("Save") }
                            }
                        }
                    }
                }
            }

            if (showCamera) {
                CustomCameraUI(
                    onDismiss = { showCamera = false },
                    onMediaCaptured = { uri ->
                        previewUri = uri
                        selectedMediaMode = "NORMAL"
                        showCamera = false
                    }
                )
            }
        }
    }
}

@Composable
fun CustomCameraUI(onDismiss: () -> Unit, onMediaCaptured: (Uri) -> Unit) {
    val context = LocalContext.current
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var videoCapture by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var isRecording by remember { mutableStateOf(false) }
    var cameraSelector by remember { mutableStateOf(CameraSelector.DEFAULT_BACK_CAMERA) }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        CameraXManager.CameraPreview(
            modifier = Modifier.fillMaxSize(),
            cameraSelector = cameraSelector,
            onCaptureReady = { ic, vc ->
                imageCapture = ic
                videoCapture = vc
            }
        )

        // Close button
        IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopStart).padding(16.dp)) {
            Text("❌", color = Color.White, fontSize = 24.sp)
        }

        // Camera controls
        Row(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 48.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = {
                cameraSelector = if (cameraSelector == CameraSelector.DEFAULT_BACK_CAMERA) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            }) {
                Text("🔄", fontSize = 24.sp)
            }

            Box(
                modifier = Modifier
                    .size(80.dp)
                    .background(if (isRecording) Color.Red else Color.White, CircleShape)
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = {
                                if (!isRecording) {
                                    imageCapture?.let {
                                        CameraXManager.takePhoto(context, it, cameraSelector == CameraSelector.DEFAULT_FRONT_CAMERA, onMediaCaptured, { })
                                    }
                                }
                            },
                            onLongPress = {
                                if (!isRecording) {
                                    videoCapture?.let {
                                        isRecording = true
                                        CameraXManager.startRecording(context, it, cameraSelector == CameraSelector.DEFAULT_FRONT_CAMERA, onMediaCaptured)
                                    }
                                }
                            },
                            onPress = {
                                tryAwaitRelease()
                                if (isRecording) {
                                    isRecording = false
                                    CameraXManager.stopRecording()
                                }
                            }
                        )
                    }
            )

            Text("Hold for Video", color = Color.White, fontSize = 12.sp)
        }
    }
}
@Composable
fun StickerPreview(url: String, viewModel: ChatViewModel) {
    var bmp by remember(url) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var isDownloading by remember(url) { mutableStateOf(false) }

    LaunchedEffect(url) {
        isDownloading = true
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val request = okhttp3.Request.Builder().url(url).build()
                val response = viewModel.client.newCall(request).execute()
                if (response.isSuccessful) {
                    val encryptedBytes = response.body?.bytes() ?: return@withContext
                    val decryptedBytes = CryptoManager.decryptBytes(encryptedBytes) ?: return@withContext
                    bmp = android.graphics.BitmapFactory.decodeByteArray(decryptedBytes, 0, decryptedBytes.size)
                }
            } catch (e: Exception) { e.printStackTrace() }
            isDownloading = false
        }
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (bmp != null) {
            Image(bitmap = bmp!!.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize())
        } else if (isDownloading) {
            CircularProgressIndicator(color = WaAccent, modifier = Modifier.size(20.dp))
        } else {
            Text("⚠️", fontSize = 20.sp)
        }
    }
}
