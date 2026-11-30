package ru.deelter.absolutecinema.client.media;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class CacheBudgetTest {

	@Test
	void simultaneousDownloadsShareOneHardCap() throws Exception {
		AtomicLong onDisk = new AtomicLong();
		CacheBudget budget = new CacheBudget(() -> 1000, onDisk::get);
		// four writers race for 1000 bytes in chunks of 10: together never more than the cap
		AtomicLong granted = new AtomicLong();
		Thread[] writers = new Thread[4];
		for (int w = 0; w < writers.length; w++) {
			writers[w] = Thread.ofPlatform().start(() -> {
				for (int i = 0; i < 100; i++) {
					if (budget.reserve(10)) {
						granted.addAndGet(10);
						onDisk.addAndGet(10);
						budget.written(10);
					}
				}
			});
		}
		for (Thread writer : writers) {
			writer.join();
		}
		assertEquals(1000, granted.get());
		assertFalse(budget.reserve(10));
		assertFalse(budget.hasRoom(10));
	}

	@Test
	void roomComesBackOnceFilesAreFreed() {
		AtomicLong onDisk = new AtomicLong(1000);
		CacheBudget budget = new CacheBudget(() -> 1000, onDisk::get);
		budget.measured(1000);
		assertFalse(budget.reserve(10));
		// a cancelled download's part is deleted and the cleaner measures again
		onDisk.set(400);
		budget.measured(onDisk.get());
		assertTrue(budget.reserve(600));
		assertFalse(budget.reserve(1));
		// a reservation that was not written gives its room back
		budget.cancel(600);
		assertTrue(budget.reserve(600));
	}
}
