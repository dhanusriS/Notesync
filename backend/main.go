package main

import (
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"time"

	"github.com/gorilla/websocket"
)

var upgrader = websocket.Upgrader{
	ReadBufferSize:  1024,
	WriteBufferSize: 1024,
	CheckOrigin: func(r *http.Request) bool {
		return true // Allow all for testing
	},
}

func serveWs(hub *Hub, w http.ResponseWriter, r *http.Request) {
	userID := r.URL.Query().Get("id")
	if userID == "" {
		http.Error(w, "User ID is required in query param ?id=", http.StatusBadRequest)
		return
	}

	conn, err := upgrader.Upgrade(w, r, nil)
	if err != nil {
		log.Println(err)
		return
	}
	client := &Client{hub: hub, conn: conn, send: make(chan *Message, 256), userID: userID}
	client.hub.register <- client

	log.Printf("User %s connected.", userID)

	go client.writePump()
	go client.readPump()
}

func handleUpload(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Invalid method", http.StatusMethodNotAllowed)
		return
	}

	// Limit upload size (50MB max)
	r.ParseMultipartForm(50 << 20)

	file, _, err := r.FormFile("media")
	if err != nil {
		http.Error(w, "Error retrieving file", http.StatusBadRequest)
		return
	}
	defer file.Close()

	// Create a unique filename for the encrypted blob
	filename := fmt.Sprintf("%d.enc", time.Now().UnixNano())
	filepath := "uploads/" + filename

	dst, err := os.Create(filepath)
	if err != nil {
		http.Error(w, "Error saving file", http.StatusInternalServerError)
		return
	}
	defer dst.Close()

	if _, err := io.Copy(dst, file); err != nil {
		http.Error(w, "Error writing file", http.StatusInternalServerError)
		return
	}

	// Return the URL where the Android app can download the encrypted file
	// We use localhost because of the ADB Reverse tunnel
	fileUrl := fmt.Sprintf("http://localhost:8080/media/%s", filename)
	w.Write([]byte(fileUrl))
	
	log.Printf("Secure Media Uploaded: %s", filename)
}

func main() {
	log.Println("Starting Secure Chat Server on :8080...")

	// Ensure uploads directory exists
	os.MkdirAll("uploads", os.ModePerm)

	hub := newHub()
	go hub.run()

	// 1. WebSocket Route
	http.HandleFunc("/ws", func(w http.ResponseWriter, r *http.Request) {
		serveWs(hub, w, r)
	})

	// 2. Encrypted Media Upload Route
	http.HandleFunc("/upload", handleUpload)

	// 3. Encrypted Media Download Route (Static File Server)
	fs := http.FileServer(http.Dir("uploads"))
	http.Handle("/media/", http.StripPrefix("/media/", fs))

	err := http.ListenAndServe(":8080", nil)
	if err != nil {
		log.Fatal("ListenAndServe: ", err)
	}
}
