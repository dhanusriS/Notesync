package main

import (
	"sync"
)

// OfflineQueue manages messages for users who are currently disconnected.
// For production, this can be swapped with Redis.
type OfflineQueue struct {
	mu       sync.Mutex
	messages map[string][]*Message
}

func newOfflineQueue() *OfflineQueue {
	return &OfflineQueue{
		messages: make(map[string][]*Message),
	}
}

// Enqueue adds a message to the offline user's queue
func (q *OfflineQueue) Enqueue(userID string, msg *Message) {
	q.mu.Lock()
	defer q.mu.Unlock()
	q.messages[userID] = append(q.messages[userID], msg)
}

// DequeueAll retrieves all pending messages for a user and deletes them from the queue
func (q *OfflineQueue) DequeueAll(userID string) []*Message {
	q.mu.Lock()
	defer q.mu.Unlock()

	msgs, exists := q.messages[userID]
	if exists {
		// Delete the messages to ensure they are never stored permanently!
		delete(q.messages, userID)
		return msgs
	}
	return nil
}
