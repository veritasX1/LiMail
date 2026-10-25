"""Who LiMail trusts (twin of Trust.kt): the system's certificate authorities, as everywhere – or, after the user
said "Fortfahren" in the dialog, exactly the one certificate they saw (pinned by its SHA-256). A pinned account
trusts nothing else, so a different certificate later asks again."""

import hashlib
import socket
import ssl
from datetime import timezone


def fingerprint(der):
    return ":".join(f"{b:02X}" for b in hashlib.sha256(der).digest())


class UntrustedServer(Exception):
    """What Apple's "Identität des Servers kann nicht überprüft werden" shows: who it claims to be, who issued it,
    until when, and its fingerprint."""

    def __init__(self, host, der):
        super().__init__(f"untrusted certificate for {host}")
        self.host = host
        self.der = der
        self.fingerprint = fingerprint(der)
        self.subject = self.issuer = ""
        self.valid_until = None
        self.self_signed = False
        try:
            from cryptography import x509
            cert = x509.load_der_x509_certificate(der)
            self.subject = cert.subject.rfc4514_string()
            self.issuer = cert.issuer.rfc4514_string()
            self.valid_until = cert.not_valid_after_utc.astimezone(timezone.utc)
            self.self_signed = cert.subject == cert.issuer
        except Exception:
            pass


def context(pin):
    """With a pin the name and authorities do not matter – it is exactly that certificate; [check] compares it."""
    if pin:
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
    else:
        ctx = ssl.create_default_context()
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    return ctx


def check(sock, host, pin):
    """After the handshake: a pinned server must show the pinned certificate, nothing is sent before."""
    if not pin:
        return
    der = sock.getpeercert(binary_form=True)
    if not der or fingerprint(der) != pin:
        raise UntrustedServer(host, der or b"")


def fetch_certificate(host, port, starttls=None, timeout=15):
    """The certificate a server shows, for the dialog – no login, nothing sent but the TLS greeting
    (and for STARTTLS the plain upgrade command)."""
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    with socket.create_connection((host, port), timeout=timeout) as raw:
        if starttls == "imap":
            raw.recv(4096)
            raw.sendall(b"a STARTTLS\r\n")
            raw.recv(4096)
        elif starttls == "smtp":
            raw.recv(4096)
            raw.sendall(b"EHLO limail\r\n")
            raw.recv(4096)
            raw.sendall(b"STARTTLS\r\n")
            raw.recv(4096)
        with ctx.wrap_socket(raw, server_hostname=host) as tls:
            return tls.getpeercert(binary_form=True)
