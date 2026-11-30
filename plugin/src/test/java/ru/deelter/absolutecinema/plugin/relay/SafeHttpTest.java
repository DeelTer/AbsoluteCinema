package ru.deelter.absolutecinema.plugin.relay;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafeHttpTest {

	@Test
	void privateRangesAreNotPublic() throws Exception {
		for (String address : new String[]{"127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.1.1", "169.254.169.254",
				"100.64.0.1", "0.0.0.0", "::1", "fc00::1", "fe80::1", "::ffff:127.0.0.1", "::ffff:10.0.0.1"}) {
			assertFalse(SafeHttp.isPublic(InetAddress.getByName(address)), address);
		}
		assertTrue(SafeHttp.isPublic(InetAddress.getByName("1.1.1.1")));
		assertTrue(SafeHttp.isPublic(InetAddress.getByName("2606:4700:4700::1111")));
	}

	@Test
	void refusesLocalLinks() {
		assertThrows(Exception.class, () -> SafeHttp.checkPublic(URI.create("http://127.0.0.1/a.mp4")));
		assertThrows(Exception.class, () -> SafeHttp.checkPublic(URI.create("http://localhost:25565/")));
		assertThrows(Exception.class, () -> SafeHttp.checkPublic(URI.create("gopher://1.1.1.1/")));
	}
}
