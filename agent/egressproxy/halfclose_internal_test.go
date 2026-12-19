package egressproxy

import (
	"bufio"
	"net"
	"testing"
	"time"
)

type halfCloseStub struct {
	net.Conn
	writeClosed bool
	readClosed  bool
}

func (c *halfCloseStub) Read([]byte) (int, error)         { return 0, nil }
func (c *halfCloseStub) Write(p []byte) (int, error)      { return len(p), nil }
func (c *halfCloseStub) Close() error                     { return nil }
func (c *halfCloseStub) LocalAddr() net.Addr              { return nil }
func (c *halfCloseStub) RemoteAddr() net.Addr             { return nil }
func (c *halfCloseStub) SetDeadline(time.Time) error      { return nil }
func (c *halfCloseStub) SetReadDeadline(time.Time) error  { return nil }
func (c *halfCloseStub) SetWriteDeadline(time.Time) error { return nil }
func (c *halfCloseStub) CloseWrite() error                { c.writeClosed = true; return nil }
func (c *halfCloseStub) CloseRead() error                 { c.readClosed = true; return nil }

func TestBufferedConnDelegatesHalfClose(t *testing.T) {
	stub := &halfCloseStub{}
	connection := &bufferedConn{Conn: stub, reader: bufio.NewReader(stub)}
	if err := connection.CloseWrite(); err != nil {
		t.Fatalf("CloseWrite: %v", err)
	}
	if !stub.writeClosed {
		t.Fatal("CloseWrite did not reach the underlying connection")
	}
	if err := connection.CloseRead(); err != nil {
		t.Fatalf("CloseRead: %v", err)
	}
	if !stub.readClosed {
		t.Fatal("CloseRead did not reach the underlying connection")
	}
}
