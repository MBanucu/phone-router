package dnswire

import (
	"encoding/binary"
	"errors"
	"fmt"
	"io"
)

// ReadTCPMessage reads one length-prefixed DNS message bounded by
// MaxPacketSize.
func ReadTCPMessage(reader io.Reader) ([]byte, error) {
	if reader == nil {
		return nil, errors.New("DNS TCP reader must not be nil")
	}
	var prefix [2]byte
	if _, err := io.ReadFull(reader, prefix[:]); err != nil {
		return nil, fmt.Errorf("read DNS TCP length: %w", err)
	}
	size := int(binary.BigEndian.Uint16(prefix[:]))
	if size < HeaderSize || size > MaxPacketSize {
		return nil, fmt.Errorf("DNS TCP message size %d is out of bounds", size)
	}
	message := make([]byte, size)
	if _, err := io.ReadFull(reader, message); err != nil {
		return nil, fmt.Errorf("read DNS TCP message: %w", err)
	}
	return message, nil
}

// WriteTCPMessage writes one length-prefixed DNS message bounded by
// MaxPacketSize.
func WriteTCPMessage(writer io.Writer, message []byte) error {
	if writer == nil {
		return errors.New("DNS TCP writer must not be nil")
	}
	if len(message) < HeaderSize || len(message) > MaxPacketSize {
		return fmt.Errorf("DNS TCP message size %d is out of bounds", len(message))
	}
	var prefix [2]byte
	binary.BigEndian.PutUint16(prefix[:], uint16(len(message)))
	if err := writeFull(writer, prefix[:]); err != nil {
		return fmt.Errorf("write DNS TCP length: %w", err)
	}
	if err := writeFull(writer, message); err != nil {
		return fmt.Errorf("write DNS TCP message: %w", err)
	}
	return nil
}

func writeFull(writer io.Writer, data []byte) error {
	written, err := writer.Write(data)
	if err != nil {
		return err
	}
	if written != len(data) {
		return io.ErrShortWrite
	}
	return nil
}
