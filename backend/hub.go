package main

import "log"

type Message struct {
	From    string `json:"from"`
	To      string `json:"to"`
	Content string `json:"content"` // Encrypted payload in E2EE
}

type Hub struct {
	// Registered clients. Maps userID string to *Client
	clients map[string]*Client

	// Inbound messages from the clients to route.
	route chan *Message

	// Register requests from the clients.
	register chan *Client

	// Unregister requests from clients.
	unregister chan *Client

	// Offline message queue for disconnected users
	offlineQueue *OfflineQueue
}

func newHub() *Hub {
	return &Hub{
		route:        make(chan *Message),
		register:     make(chan *Client),
		unregister:   make(chan *Client),
		clients:      make(map[string]*Client),
		offlineQueue: newOfflineQueue(),
	}
}

func (h *Hub) run() {
	for {
		select {
		case client := <-h.register:
			if oldClient, exists := h.clients[client.userID]; exists {
				// Close the old client's channel to free up its writePump immediately
				close(oldClient.send)
			}
			// Register client using their userID
			h.clients[client.userID] = client
			log.Printf("User %s registered in Hub.", client.userID)

			// Check if they have any pending offline messages!
			pendingMessages := h.offlineQueue.DequeueAll(client.userID)
			if len(pendingMessages) > 0 {
				log.Printf("Delivering %d pending offline messages to %s", len(pendingMessages), client.userID)
				for _, msg := range pendingMessages {
					// We use a non-blocking send here
					select {
					case client.send <- msg:
					default:
						// If the client channel is full/blocked immediately, close it
						close(client.send)
						delete(h.clients, client.userID)
					}
				}
			}

		case client := <-h.unregister:
			if currentClient, ok := h.clients[client.userID]; ok && currentClient == client {
				delete(h.clients, client.userID)
				close(client.send)
				log.Printf("User %s disconnected.", client.userID)
			}

		case message := <-h.route:
			// Find the recipient client
			if recipientClient, ok := h.clients[message.To]; ok {
				select {
				case recipientClient.send <- message:
					// Message routed successfully
					log.Printf("Routed message live from %s to %s", message.From, message.To)
				default:
					close(recipientClient.send)
					delete(h.clients, recipientClient.userID)
				}
			} else {
				// Recipient offline! Store in the offline queue.
				log.Printf("User %s is offline. Queuing message from %s", message.To, message.From)
				h.offlineQueue.Enqueue(message.To, message)
			}
		}
	}
}
