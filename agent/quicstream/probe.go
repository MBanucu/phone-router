package quicstream

import (
	"fmt"
	"io"
)

// ProbeStatus is the single status byte answered on a PROBE stream.
type ProbeStatus byte

const (
	// ProbeEstablished reports that the origin TCP connection was accepted.
	ProbeEstablished ProbeStatus = 0x00
	// ProbeFailed reports that dialing the origin TCP port failed.
	ProbeFailed ProbeStatus = 0x01
)

// WriteProbeStatus validates and writes the one-byte PROBE status.
func WriteProbeStatus(w io.Writer, status ProbeStatus) error {
	if err := validateProbeStatus(status); err != nil {
		return err
	}
	if _, err := w.Write([]byte{byte(status)}); err != nil {
		return fmt.Errorf("write quic probe status: %w", err)
	}
	return nil
}

// ReadProbeStatus reads and validates the one-byte PROBE status.
func ReadProbeStatus(r io.Reader) (ProbeStatus, error) {
	var buffer [1]byte
	if _, err := io.ReadFull(r, buffer[:]); err != nil {
		return 0, fmt.Errorf("read quic probe status: %w", err)
	}
	status := ProbeStatus(buffer[0])
	if err := validateProbeStatus(status); err != nil {
		return 0, err
	}
	return status, nil
}

func validateProbeStatus(status ProbeStatus) error {
	switch status {
	case ProbeEstablished, ProbeFailed:
		return nil
	default:
		return fmt.Errorf("quic probe status 0x%02x is unknown", byte(status))
	}
}
