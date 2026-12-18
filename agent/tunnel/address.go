package tunnel

import (
	"errors"
	"fmt"
	"strconv"
	"strings"
	"unicode"
)

// ValidateAddress applies the directory server's address rules to an endpoint,
// fallback or candidate value so the Go agent fails closed before registering.
func ValidateAddress(value, fieldName string) error {
	if strings.TrimSpace(fieldName) == "" {
		return errors.New("address field name must not be blank")
	}
	if strings.TrimSpace(value) == "" {
		return fmt.Errorf("%s must not be blank", fieldName)
	}
	if hasUnsafeAddressCharacter(value) {
		return fmt.Errorf("%s must not contain whitespace or control characters", fieldName)
	}
	if strings.Contains(value, "://") {
		return validateSchemeAddress(value, fieldName)
	}
	return validateAuthority(value, fieldName, true, value)
}

func hasUnsafeAddressCharacter(value string) bool {
	for index := 0; index < len(value); index++ {
		character := value[index]
		if character <= 0x20 || character == 0x7f {
			return true
		}
	}
	return false
}

func validateSchemeAddress(value, fieldName string) error {
	lower := strings.ToLower(value)
	var authority string
	portRequired := false
	switch {
	case strings.HasPrefix(lower, "http://"):
		authority = value[len("http://"):]
	case strings.HasPrefix(lower, "https://"):
		authority = value[len("https://"):]
	case strings.HasPrefix(lower, "tcp://"):
		authority = value[len("tcp://"):]
		portRequired = true
	default:
		return addressShapeError(fieldName, value)
	}
	return validateAuthority(authority, fieldName, portRequired, value)
}

func validateAuthority(authority, fieldName string, portRequired bool, original string) error {
	if authority == "" || strings.ContainsAny(authority, "/?#@\\") {
		return addressShapeError(fieldName, original)
	}
	host, port, hasPort, err := splitAuthority(authority, fieldName, original)
	if err != nil {
		return err
	}
	if err := validateHost(host, fieldName, original); err != nil {
		return err
	}
	if !portRequired && !hasPort {
		return nil
	}
	if !hasPort {
		return fmt.Errorf("%s requires host:port: %s", fieldName, original)
	}
	return validatePort(port, fieldName, original)
}

func splitAuthority(authority, fieldName, original string) (string, string, bool, error) {
	if strings.HasPrefix(authority, "[") {
		end := strings.Index(authority, "]")
		if end < 0 {
			return "", "", false, invalidHostError(fieldName, original)
		}
		host := authority[:end+1]
		remainder := authority[end+1:]
		if remainder == "" {
			return host, "", false, nil
		}
		if !strings.HasPrefix(remainder, ":") || strings.Contains(remainder[1:], ":") {
			return "", "", false, invalidHostError(fieldName, original)
		}
		return host, remainder[1:], true, nil
	}
	colon := strings.Index(authority, ":")
	if colon < 0 {
		return authority, "", false, nil
	}
	if strings.Contains(authority[colon+1:], ":") {
		return "", "", false, invalidHostError(fieldName, original)
	}
	return authority[:colon], authority[colon+1:], true, nil
}

func validateHost(host, fieldName, original string) error {
	if host == "" {
		return invalidHostError(fieldName, original)
	}
	if strings.HasPrefix(host, "[") && strings.HasSuffix(host, "]") {
		inner := host[1 : len(host)-1]
		if inner == "" {
			return invalidHostError(fieldName, original)
		}
		for _, character := range inner {
			if !isHexDigit(character) && character != ':' && character != '.' {
				return invalidHostError(fieldName, original)
			}
		}
		return nil
	}
	for _, character := range host {
		allowed := unicode.IsLetter(character) ||
			unicode.IsDigit(character) ||
			character == '.' ||
			character == '-' ||
			character == '_'
		if !allowed {
			return invalidHostError(fieldName, original)
		}
	}
	if strings.HasPrefix(host, "-") || strings.HasSuffix(host, "-") || strings.Contains(host, "..") {
		return invalidHostError(fieldName, original)
	}
	return nil
}

func isHexDigit(character rune) bool {
	return character >= '0' && character <= '9' ||
		character >= 'a' && character <= 'f' ||
		character >= 'A' && character <= 'F'
}

func validatePort(port, fieldName, original string) error {
	if port == "" {
		return invalidPortError(fieldName, original)
	}
	for index := 0; index < len(port); index++ {
		if port[index] < '0' || port[index] > '9' {
			return invalidPortError(fieldName, original)
		}
	}
	value, err := strconv.Atoi(port)
	if err != nil || value < 1 || value > 65535 {
		return invalidPortError(fieldName, original)
	}
	return nil
}

func addressShapeError(fieldName, original string) error {
	return fmt.Errorf(
		"%s must be http(s)://host[:port], tcp://host:port or host:port: %s", fieldName, original)
}

func invalidHostError(fieldName, original string) error {
	return fmt.Errorf("%s has an invalid host: %s", fieldName, original)
}

func invalidPortError(fieldName, original string) error {
	return fmt.Errorf("%s has an invalid port: %s", fieldName, original)
}
