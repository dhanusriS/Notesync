package com.example.notessync

import android.content.Context
import android.content.SharedPreferences
import android.content.ContentValues
import android.provider.MediaStore
import android.net.Uri
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.app.NotificationCompat
import androidx.lifecycle.AndroidViewModel
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class ChatMessage(
    val id: String,
    val from: String,
    val to: String,
    var content: String,
    val isMedia: Boolean = false,
    val mediaUrl: String? = null,
    val mediaMode: String? = null, 
    val mediaType: String? = null,
    var isDestroyed: Boolean = false,
    var isDeleted: Boolean = false,
    var isEdited: Boolean = false,
    var reaction: String? = null,
    var viewCount: Int = 0,
    var replySender: String? = null,
    var replyContent: String? = null,
    var isDelivered: Boolean = false,
    var isSeen: Boolean = false,
    var timestamp: Long = System.currentTimeMillis(),
    @Transient var tempFilePath: String? = null,
    @Transient var isDownloading: Boolean = false
)

class ChatViewModel(application: Application) : AndroidViewModel(application) {
    private val context = application.applicationContext
    // ⚠️ AZURE PRODUCTION SERVER CONFIGURATION ⚠️
    private val SERVER_IP = "20.198.126.234" 
    private val WS_URL = "ws://$SERVER_IP:8080/ws"
    private val HTTP_URL = "http://$SERVER_IP:8080"

    val messages = mutableStateListOf<ChatMessage>()
    private var webSocket: WebSocket? = null
    private var isConnecting = false
    
    // ADD PING INTERVAL TO PREVENT AZURE FROM DROPPING IDLE CONNECTIONS
    val client = OkHttpClient.Builder()
        .pingInterval(20, java.util.concurrent.TimeUnit.SECONDS)
        .build()
        
    private val gson = Gson()
    private var prefs: SharedPreferences? = null
    
    var myId by mutableStateOf("")
    var targetId by mutableStateOf("")
    var viewingMessage by mutableStateOf<ChatMessage?>(null)
    var isPartnerTyping by mutableStateOf(false)
    val savedStickers = mutableStateListOf<String>()
    private var typingTimeoutJob: kotlinx.coroutines.Job? = null

    private var isIntentionallyDisconnected = false
    private val pendingSends = mutableListOf<String>()

    fun startGlobalConnection(me: String) {
        if (myId == me && webSocket != null) return
        myId = me
        prefs = context.getSharedPreferences("VaultPrefs", Context.MODE_PRIVATE)
        connect()
    }

    fun startChat(context: Context, me: String, partner: String) {
        myId = me
        targetId = partner
        prefs = context.getSharedPreferences("VaultPrefs", Context.MODE_PRIVATE)
        loadHistory()
        loadSavedStickers()
        if (webSocket == null) connect()
    }

    fun exitChat() {
        targetId = ""
        isPartnerTyping = false
    }

    fun sendTyping() {
        if (myId.isBlank() || targetId.isBlank()) return
        val secureProtocolMessage = "[TYPING:${UUID.randomUUID()}]"
        val ciphertext = CryptoManager.encrypt(secureProtocolMessage)
        val payload = mapOf("from" to myId, "to" to targetId, "content" to ciphertext)
        sendOrQueue(gson.toJson(payload))
    }

    fun disconnect() {
        isIntentionallyDisconnected = true
        webSocket?.close(1000, "User logged out")
        webSocket = null
        targetId = ""
    }

    private fun saveHistory() {
        val currentMessages = messages.toList()
        val currentTarget = targetId
        viewModelScope.launch(Dispatchers.IO) {
            val json = gson.toJson(currentMessages)
            prefs?.edit()?.putString("history_$currentTarget", json)?.apply()
            
            val partnersJson = prefs?.getString("partners_list", "[]") ?: "[]"
            val type = object : TypeToken<MutableList<String>>() {}.type
            val partners: MutableList<String> = gson.fromJson(partnersJson, type)
            if (!partners.contains(currentTarget)) {
                partners.add(currentTarget)
                prefs?.edit()?.putString("partners_list", gson.toJson(partners))?.apply()
            }
        }
    }

    private fun loadHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            val json = prefs?.getString("history_$targetId", null)
            if (json != null) {
                val type = object : TypeToken<List<ChatMessage>>() {}.type
                val saved: List<ChatMessage> = gson.fromJson(json, type)
                
                withContext(Dispatchers.Main) {
                    messages.clear()
                    messages.addAll(saved)
                }
                
                var changed = false
                val updatedMessages = saved.map { msg ->
                    if (msg.from == targetId && !msg.isSeen) {
                        sendSeenReceipt(msg.id)
                        changed = true
                        msg.copy(isSeen = true)
                    } else {
                        msg
                    }
                }

                if (changed) {
                    withContext(Dispatchers.Main) {
                        messages.clear()
                        messages.addAll(updatedMessages)
                    }
                    saveHistory()
                }
            }
            withContext(Dispatchers.Main) {
                loadSavedStickers()
            }
        }
    }

    private fun loadSavedStickers() {
        val json = prefs?.getString("saved_stickers", "[]") ?: "[]"
        val type = object : TypeToken<List<String>>() {}.type
        val saved: List<String> = gson.fromJson(json, type)
        savedStickers.clear()
        savedStickers.addAll(saved)
    }

    private fun saveSticker(url: String) {
        if (!savedStickers.contains(url)) {
            savedStickers.add(url)
            prefs?.edit()?.putString("saved_stickers", gson.toJson(savedStickers.toList()))?.apply()
        }
    }

    private fun sendSeenReceipt(msgId: String) {
        if (myId.isBlank() || targetId.isBlank()) return
        val secureProtocolMessage = "[SEEN:$msgId]"
        val ciphertext = CryptoManager.encrypt(secureProtocolMessage)
        val payload = mapOf("from" to myId, "to" to targetId, "content" to ciphertext)
        sendOrQueue(gson.toJson(payload))
    }

    private fun sendDeliveredReceipt(msgId: String, sender: String) {
        if (myId.isBlank() || sender.isBlank()) return
        val secureProtocolMessage = "[DELIVERED:$msgId]"
        val ciphertext = CryptoManager.encrypt(secureProtocolMessage)
        val payload = mapOf("from" to myId, "to" to sender, "content" to ciphertext)
        sendOrQueue(gson.toJson(payload))
    }

    private fun updateMessage(msgId: String, update: (ChatMessage) -> ChatMessage) {
        val index = messages.indexOfFirst { it.id == msgId }
        if (index != -1) {
            messages[index] = update(messages[index])
            saveHistory()
        }
    }

    private fun connect() {
        if (myId.isBlank() || isConnecting) return
        isConnecting = true
        isIntentionallyDisconnected = false
        
        webSocket?.cancel()
        
        val request = Request.Builder().url("$WS_URL?id=$myId").build()
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                isConnecting = false
                viewModelScope.launch(Dispatchers.Main) {
                    if (messages.none { it.from == "System" }) {
                        messages.add(ChatMessage(UUID.randomUUID().toString(), "System", "You", "🔒 Messages and calls are end-to-end encrypted."))
                        saveHistory()
                    }
                    // Flush pending queued sends!
                    pendingSends.toList().forEach { 
                        if (webSocket.send(it)) pendingSends.remove(it)
                    }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                isConnecting = false
                if (!isIntentionallyDisconnected) {
                    viewModelScope.launch { kotlinx.coroutines.delay(2000); connect() }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                isConnecting = false
                if (!isIntentionallyDisconnected) {
                    viewModelScope.launch { kotlinx.coroutines.delay(2000); connect() }
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val map = gson.fromJson(text, Map::class.java)
                val from = map["from"] as String
                val to = map["to"] as String
                val encryptedContent = map["content"] as String
                
                val decryptedContent = CryptoManager.decrypt(encryptedContent)
                
                viewModelScope.launch(Dispatchers.Main) {
                    if (!from.trim().equals(targetId.trim(), ignoreCase = true) && from != myId && from != "System") {
                        saveBackgroundMessage(from, decryptedContent)
                        return@launch
                    }

                    if (decryptedContent.startsWith("[MSG:")) {
                        val parts = decryptedContent.split(":", limit = 3)
                        if (parts.size >= 3) {
                            val msgId = parts[1]
                            val actualText = parts[2].removeSuffix("]")
                            messages.add(ChatMessage(id = msgId, from = from, to = to, content = actualText, isDelivered = true, isSeen = true))
                            saveHistory()
                            sendDeliveredReceipt(msgId, from)
                            if (from == targetId) sendSeenReceipt(msgId)
                        }
                    } else if (decryptedContent.startsWith("[REPLY:")) {
                        val parts = decryptedContent.split(":", limit = 4)
                        if (parts.size >= 4) {
                            val msgId = parts[1]
                            val replyData = parts[2].split("|", limit = 2)
                            val rSender = replyData.getOrNull(0)
                            val rContent = replyData.getOrNull(1)
                            val actualText = parts[3].removeSuffix("]")
                            messages.add(ChatMessage(id = msgId, from = from, to = to, content = actualText, replySender = rSender, replyContent = rContent, isDelivered = true, isSeen = true))
                            saveHistory()
                            sendDeliveredReceipt(msgId, from)
                            if (from == targetId) sendSeenReceipt(msgId)
                        }
                    } else if (decryptedContent.startsWith("[MEDIA:")) {
                        val parts = decryptedContent.split(":", limit = 5)
                        if (parts.size >= 5) {
                            val msgId = parts[1]
                            messages.add(ChatMessage(id = msgId, from = from, to = to, content = "Media", isMedia = true, mediaMode = parts[2], mediaType = parts[3], mediaUrl = parts[4].removeSuffix("]"), isDelivered = true, isSeen = true))
                            saveHistory()
                            sendDeliveredReceipt(msgId, from)
                            if (from == targetId) sendSeenReceipt(msgId)
                        }
                    } else if (decryptedContent.startsWith("[DELETE:")) {
                        val parts = decryptedContent.split(":", limit = 2)
                        if (parts.size >= 2) {
                            updateMessage(parts[1].removeSuffix("]")) { it.copy(isDeleted = true) }
                        }
                    } else if (decryptedContent.startsWith("[REACT:")) {
                        val parts = decryptedContent.split(":", limit = 3)
                        if (parts.size >= 3) {
                            updateMessage(parts[1]) { it.copy(reaction = parts[2].removeSuffix("]")) }
                        }
                    } else if (decryptedContent.startsWith("[SEEN:")) {
                        val parts = decryptedContent.split(":", limit = 2)
                        if (parts.size >= 2) {
                            updateMessage(parts[1].removeSuffix("]")) { it.copy(isDelivered = true, isSeen = true) }
                        }
                    } else if (decryptedContent.startsWith("[DELIVERED:")) {
                        val parts = decryptedContent.split(":", limit = 2)
                        if (parts.size >= 2) {
                            updateMessage(parts[1].removeSuffix("]")) { it.copy(isDelivered = true) }
                        }
                    } else if (decryptedContent.startsWith("[EDIT:")) {
                        val parts = decryptedContent.split(":", limit = 3)
                        if (parts.size >= 3) {
                            val msgId = parts[1]
                            val newText = parts[2].removeSuffix("]")
                            updateMessage(msgId) { it.copy(content = newText, isEdited = true) }
                        }
                    } else if (decryptedContent.startsWith("[TYPING:")) {
                        if (from.trim().equals(targetId.trim(), ignoreCase = true)) {
                            isPartnerTyping = true
                            typingTimeoutJob?.cancel()
                            typingTimeoutJob = viewModelScope.launch {
                                kotlinx.coroutines.delay(2000)
                                isPartnerTyping = false
                            }
                        }
                    }
                }
            }
        })
    }

    private fun sendOrQueue(payload: String) {
        val sent = webSocket?.send(payload) ?: false
        if (!sent) pendingSends.add(payload)
    }

    private fun saveBackgroundMessage(sender: String, decryptedContent: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val json = prefs?.getString("history_$sender", null)
            val type = object : TypeToken<MutableList<ChatMessage>>() {}.type
            val bgMessages: MutableList<ChatMessage> = if (json != null) {
                gson.fromJson(json, type) ?: mutableListOf()
            } else mutableListOf()

            var newMsg: ChatMessage? = null

            if (decryptedContent.startsWith("[MSG:")) {
                val parts = decryptedContent.split(":", limit = 3)
                if (parts.size >= 3) {
                    val msgId = parts[1]
                    newMsg = ChatMessage(id = msgId, from = sender, to = myId, content = parts[2].removeSuffix("]"))
                    sendDeliveredReceipt(msgId, sender)
                }
            } else if (decryptedContent.startsWith("[REPLY:")) {
                val parts = decryptedContent.split(":", limit = 4)
                if (parts.size >= 4) {
                    val msgId = parts[1]
                    val rData = parts[2].split("|", limit = 2)
                    newMsg = ChatMessage(id = msgId, from = sender, to = myId, content = parts[3].removeSuffix("]"), replySender = rData.getOrNull(0), replyContent = rData.getOrNull(1))
                    sendDeliveredReceipt(msgId, sender)
                }
            } else if (decryptedContent.startsWith("[MEDIA:")) {
                val parts = decryptedContent.split(":", limit = 5)
                if (parts.size >= 5) {
                    val msgId = parts[1]
                    newMsg = ChatMessage(id = msgId, from = sender, to = myId, content = "Media", isMedia = true, mediaMode = parts[2], mediaType = parts[3], mediaUrl = parts[4].removeSuffix("]"))
                    sendDeliveredReceipt(msgId, sender)
                }
            } else if (decryptedContent.startsWith("[DELETE:")) {
                val parts = decryptedContent.split(":", limit = 2)
                if (parts.size >= 2) {
                    val msgId = parts[1].removeSuffix("]")
                    val idx = bgMessages.indexOfFirst { it.id == msgId }
                    if (idx != -1) bgMessages[idx] = bgMessages[idx].copy(isDeleted = true)
                }
            } else if (decryptedContent.startsWith("[REACT:")) {
                val parts = decryptedContent.split(":", limit = 3)
                if (parts.size >= 3) {
                    val msgId = parts[1]
                    val idx = bgMessages.indexOfFirst { it.id == msgId }
                    if (idx != -1) bgMessages[idx] = bgMessages[idx].copy(reaction = parts[2].removeSuffix("]"))
                }
            } else if (decryptedContent.startsWith("[EDIT:")) {
                val parts = decryptedContent.split(":", limit = 3)
                if (parts.size >= 3) {
                    val msgId = parts[1]
                    val newText = parts[2].removeSuffix("]")
                    val idx = bgMessages.indexOfFirst { it.id == msgId }
                    if (idx != -1) bgMessages[idx] = bgMessages[idx].copy(content = newText, isEdited = true)
                }
            } else if (decryptedContent.startsWith("[DELIVERED:")) {
                val parts = decryptedContent.split(":", limit = 2)
                if (parts.size >= 2) {
                    val msgId = parts[1].removeSuffix("]")
                    val idx = bgMessages.indexOfFirst { it.id == msgId }
                    if (idx != -1) bgMessages[idx] = bgMessages[idx].copy(isDelivered = true)
                }
            } else if (decryptedContent.startsWith("[SEEN:")) {
                val parts = decryptedContent.split(":", limit = 2)
                if (parts.size >= 2) {
                    val msgId = parts[1].removeSuffix("]")
                    val idx = bgMessages.indexOfFirst { it.id == msgId }
                    if (idx != -1) bgMessages[idx] = bgMessages[idx].copy(isDelivered = true, isSeen = true)
                }
            }

            if (newMsg != null) {
                bgMessages.add(newMsg)
                withContext(Dispatchers.Main) {
                    showStealthNotification()
                }
            }
            
            prefs?.edit()?.putString("history_$sender", gson.toJson(bgMessages))?.apply()

            // Ensure partner is in list
            val partnersJson = prefs?.getString("partners_list", "[]") ?: "[]"
            val pType = object : TypeToken<MutableList<String>>() {}.type
            val partners: MutableList<String> = gson.fromJson(partnersJson, pType)
            if (!partners.contains(sender)) {
                partners.add(sender)
                prefs?.edit()?.putString("partners_list", gson.toJson(partners))?.apply()
            }
        }
    }

    private fun showStealthNotification() {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel("task_channel", "Tasks", NotificationManager.IMPORTANCE_HIGH)
            manager.createNotificationChannel(channel)
        }
        val notif = NotificationCompat.Builder(context, "task_channel")
            .setSmallIcon(android.R.drawable.ic_menu_agenda)
            .setContentTitle("Task Reminder")
            .setContentText("You have a pending task")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        manager.notify(1, notif)
    }

    fun saveToGallery(context: Context, msg: ChatMessage) {
        val path = msg.tempFilePath ?: return
        val file = java.io.File(path)
        if (!file.exists()) return
        
        val contentValues = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "Vault_${System.currentTimeMillis()}")
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, if (msg.mediaType == "video") "video/mp4" else "image/jpeg")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, if (msg.mediaType == "video") "Movies/Vault" else "Pictures/Vault")
            }
        }
        
        val uri = if (msg.mediaType == "video") {
            context.contentResolver.insert(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, contentValues)
        } else {
            context.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
        }
        
        uri?.let { destinationUri ->
            context.contentResolver.openOutputStream(destinationUri)?.use { outputStream ->
                file.inputStream().use { inputStream ->
                    inputStream.copyTo(outputStream)
                }
            }
            android.widget.Toast.makeText(context, "Saved to gallery!", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    fun sendSavedSticker(url: String, replyTo: ChatMessage? = null) {
        val msgId = java.util.UUID.randomUUID().toString()
        val newMsg = ChatMessage(id = msgId, from = myId, to = targetId, content = "Sticker", isMedia = true, mediaMode = "STICKER", mediaType = "image", mediaUrl = url, replySender = replyTo?.from, replyContent = replyTo?.content)
        messages.add(newMsg)
        saveHistory()
        
        val secureProtocolMessage = "[MEDIA:$msgId:STICKER:image:$url]"
        val ciphertext = CryptoManager.encrypt(secureProtocolMessage)
        val payload = mapOf("from" to myId, "to" to targetId, "content" to ciphertext)
        sendOrQueue(gson.toJson(payload))
    }

    fun sendMessage(plaintext: String, replyTo: ChatMessage? = null) {
        if (plaintext.isBlank()) return
        val msgId = UUID.randomUUID().toString()
        
        val newMsg = ChatMessage(id = msgId, from = myId, to = targetId, content = plaintext, replySender = replyTo?.from, replyContent = replyTo?.content)
        messages.add(newMsg)
        saveHistory()
        
        val secureProtocolMessage = if (replyTo != null) {
            "[REPLY:$msgId:${replyTo.from}|${replyTo.content}:$plaintext]"
        } else {
            "[MSG:$msgId:$plaintext]"
        }
        
        val ciphertext = CryptoManager.encrypt(secureProtocolMessage)
        val payload = mapOf("from" to myId, "to" to targetId, "content" to ciphertext)
        sendOrQueue(gson.toJson(payload))
    }

    fun deleteForMe(msg: ChatMessage) {
        updateMessage(msg.id) { it.copy(isDeleted = true) }
    }

    fun deleteForEveryone(msg: ChatMessage) {
        updateMessage(msg.id) { it.copy(isDeleted = true) }
        val secureProtocolMessage = "[DELETE:${msg.id}]"
        val ciphertext = CryptoManager.encrypt(secureProtocolMessage)
        val payload = mapOf("from" to myId, "to" to targetId, "content" to ciphertext)
        sendOrQueue(gson.toJson(payload))
    }

    fun editMessage(msg: ChatMessage, newText: String) {
        if (newText.isBlank() || msg.from != myId) return
        updateMessage(msg.id) { it.copy(content = newText, isEdited = true) }
        val secureProtocolMessage = "[EDIT:${msg.id}:$newText]"
        val ciphertext = CryptoManager.encrypt(secureProtocolMessage)
        val payload = mapOf("from" to myId, "to" to targetId, "content" to ciphertext)
        sendOrQueue(gson.toJson(payload))
    }

    fun reactToMessage(msg: ChatMessage, emoji: String) {
        updateMessage(msg.id) { it.copy(reaction = emoji) }
        val secureProtocolMessage = "[REACT:${msg.id}:$emoji]"
        val ciphertext = CryptoManager.encrypt(secureProtocolMessage)
        val payload = mapOf("from" to myId, "to" to targetId, "content" to ciphertext)
        sendOrQueue(gson.toJson(payload))
    }

    fun uploadEncryptedMedia(context: Context, uri: Uri, mode: String, forcedType: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val mimeType = context.contentResolver.getType(uri)
                val type = forcedType ?: mimeType?.let { if (it.startsWith("video/")) "video" else "image" } 
                    ?: if (uri.toString().contains(".mp4", ignoreCase = true)) "video" else "image"
                val msgId = UUID.randomUUID().toString()

                var finalBytes: ByteArray? = null
                
                if (type == "image") {
                    val mimeTypeStr = mimeType ?: context.contentResolver.getType(uri) ?: ""
                    val isGif = mimeTypeStr.contains("gif", ignoreCase = true) || uri.toString().lowercase().endsWith(".gif")
                    
                    if (isGif) {
                        // Return null to fall back to reading raw GIF bytes
                        finalBytes = null
                    } else if (mode == "STICKER") {
                        finalBytes = ImageUtils.processImageForUpload(context, uri, maxDimension = 512, isSticker = true)
                    } else {
                        finalBytes = ImageUtils.processImageForUpload(context, uri)
                    }
                }

                if (finalBytes == null) {
                    val inputStream = context.contentResolver.openInputStream(uri)
                    finalBytes = inputStream?.readBytes() ?: return@launch
                    inputStream.close()
                }

                val encryptedBytes = CryptoManager.encryptBytes(finalBytes!!) ?: return@launch

                val requestBody = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("media", "vault.enc", encryptedBytes.toRequestBody("application/octet-stream".toMediaTypeOrNull()))
                    .build()

                val request = Request.Builder().url("$HTTP_URL/upload").post(requestBody).build()
                val response = client.newCall(request).execute()
                
                    if (response.isSuccessful) {
                        val mediaUrl = response.body?.string() ?: return@launch
                        val publicMediaUrl = mediaUrl.replace("localhost", SERVER_IP).replace("127.0.0.1", SERVER_IP)
                        
                        if (mode == "STICKER") {
                            saveSticker(publicMediaUrl)
                        }

                        val secureProtocolMessage = "[MEDIA:$msgId:$mode:$type:$publicMediaUrl]"
                    
                    withContext(Dispatchers.Main) {
                        var tempPath: String? = null
                        
                        if (mode == "NORMAL" || mode == "STICKER") {
                            val mimeTypeStr = mimeType ?: context.contentResolver.getType(uri) ?: ""
                            val isGif = mimeTypeStr.contains("gif", ignoreCase = true) || uri.toString().lowercase().endsWith(".gif")
                            
                            val ext = if (type == "video") ".mp4" else if (isGif) ".gif" else if (mode == "STICKER") ".png" else ".jpg"
                            val tempFile = File.createTempFile("sent_media_", ext, context.cacheDir)
                            FileOutputStream(tempFile).use { it.write(finalBytes) }
                            tempPath = tempFile.absolutePath
                        }
                        
                        val msg = ChatMessage(id = msgId, from = myId, to = targetId, content = "Media", isMedia = true, mediaUrl = publicMediaUrl, mediaMode = mode, mediaType = type, isDestroyed = false, tempFilePath = tempPath)
                        messages.add(msg)
                        saveHistory()
                    }

                    val ciphertext = CryptoManager.encrypt(secureProtocolMessage)
                    val payload = mapOf("from" to myId, "to" to targetId, "content" to ciphertext)
                    withContext(Dispatchers.Main) {
                        sendOrQueue(gson.toJson(payload))
                    }
                }
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    fun handleMediaClick(context: Context, msg: ChatMessage) {
        if (msg.isDestroyed || msg.mediaUrl == null || msg.isDownloading) return

        if (msg.tempFilePath != null) {
            if (msg.mediaMode != "STICKER") {
                viewingMessage = msg
                if (msg.mediaMode != "NORMAL") {
                    updateMessage(msg.id) { it.copy(viewCount = it.viewCount + 1) }
                }
            }
        } else {
            msg.isDownloading = true
            updateMessage(msg.id) { it } 

            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val request = Request.Builder().url(msg.mediaUrl).build()
                    val response = client.newCall(request).execute()
                    if (response.isSuccessful) {
                        val encryptedBytes = response.body?.bytes() ?: return@launch
                        val decryptedBytes = CryptoManager.decryptBytes(encryptedBytes) ?: return@launch
                        
                        val ext = if (msg.mediaType == "video") ".mp4" else if (msg.mediaMode == "STICKER") ".png" else ".jpg"
                        val tempFile = File.createTempFile("recv_media_", ext, context.cacheDir)
                        FileOutputStream(tempFile).use { it.write(decryptedBytes) }
                        
                        withContext(Dispatchers.Main) {
                            msg.isDownloading = false
                            updateMessage(msg.id) { it.copy(tempFilePath = tempFile.absolutePath) }
                            
                            if (msg.mediaMode != "NORMAL" && msg.mediaMode != "STICKER") {
                                updateMessage(msg.id) { it.copy(viewCount = it.viewCount + 1) }
                                viewingMessage = messages.find { it.id == msg.id }
                            }
                        }
                    } else {
                        withContext(Dispatchers.Main) { msg.isDownloading = false; updateMessage(msg.id) { it } }
                    }
                } catch (e: Exception) { 
                    e.printStackTrace()
                    withContext(Dispatchers.Main) { msg.isDownloading = false; updateMessage(msg.id) { it } }
                }
            }
        }
    }

    fun closeMedia() {
        val msg = viewingMessage ?: return
        if (msg.mediaMode == "VIEW_ONCE") {
            if (msg.tempFilePath != null) { File(msg.tempFilePath!!).delete() }
            updateMessage(msg.id) { it.copy(tempFilePath = null, isDestroyed = true) }
        } else if (msg.mediaMode == "REPLAY") {
            if (msg.tempFilePath != null) { File(msg.tempFilePath!!).delete() }
            updateMessage(msg.id) { 
                it.copy(tempFilePath = null, isDestroyed = (it.viewCount >= 2)) 
            }
        }
        viewingMessage = null
    }

    override fun onCleared() {
        super.onCleared()
        disconnect()
    }
}
