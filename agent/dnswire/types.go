// Package dnswire parses and encodes the bounded DNS wire subset used by the
// Go agent's local DNS server and virtual registrar.
package dnswire

const (
	// HeaderSize is the fixed DNS message header length in bytes.
	HeaderSize = 12
	// MaxPacketSize bounds one UDP packet or TCP DNS message.
	MaxPacketSize = 4096
	// MaxNameBytes is the wire limit for a domain name including its root byte.
	MaxNameBytes = 255
	// MaxLabelBytes is the maximum length of one DNS label.
	MaxLabelBytes = 63

	maxPointerJumps = 20
)

// Type is a DNS resource record type.
type Type uint16

// Supported DNS record types.
const (
	TypeA    Type = 1
	TypeAAAA Type = 28
)

// Class is a DNS resource record class.
type Class uint16

// ClassIN is the Internet class.
const ClassIN Class = 1

// RCode is a DNS response code.
type RCode uint16

// DNS response codes used by the agent.
const (
	RCodeNoError  RCode = 0
	RCodeFormErr  RCode = 1
	RCodeServFail RCode = 2
	RCodeNXDomain RCode = 3
	RCodeNotImp   RCode = 4
	RCodeRefused  RCode = 5
)

// Query is one parsed DNS question. Labels preserve the wire case.
type Query struct {
	ID     uint16
	Flags  uint16
	Labels []string
	Name   string
	Type   Type
	Class  Class
}

// Opcode returns the query opcode from the header flags.
func (q Query) Opcode() uint16 {
	return (q.Flags >> 11) & 0x0f
}

// Answer is one resource record appended to a response.
type Answer struct {
	Type Type
	TTL  uint32
	Data []byte
}

// Response describes the header fields and answers to encode for a query.
type Response struct {
	Answers            []Answer
	RCode              RCode
	Authoritative      bool
	RecursionAvailable bool
}
