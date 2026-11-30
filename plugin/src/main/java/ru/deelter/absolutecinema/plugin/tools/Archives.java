package ru.deelter.absolutecinema.plugin.tools;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Takes one executable out of a release archive. Nothing else is unpacked, so no path in the archive matters. */
public final class Archives {

	private static final long MAX_MEMBER = 512L << 20;

	private Archives() {
	}

	/**
	 * @param member exact path in a tar archive; in a zip the first file named like its last part is taken
	 */
	public static void extract(Path archive, String member, Path target) throws IOException {
		Files.createDirectories(target.toAbsolutePath().getParent());
		Path part = Files.createTempFile(target.toAbsolutePath().getParent(), target.getFileName().toString(), ".part");
		try {
			String fileName = member.substring(member.lastIndexOf('/') + 1);
			if (archive.getFileName().toString().endsWith(".bin")) {
				// not an archive: the executable itself
				try (InputStream in = Files.newInputStream(archive)) {
					copyCapped(in, part);
				}
			} else if (archive.getFileName().toString().endsWith(".zip")) {
				try (ZipFile zip = new ZipFile(archive.toFile())) {
					ZipEntry entry = zip.stream()
							.filter(e -> !e.isDirectory() && !e.getName().startsWith("__MACOSX/"))
							.filter(e -> e.getName().equals(member) || e.getName().equals(fileName)
									|| e.getName().endsWith("/" + fileName))
							.findFirst()
							.orElseThrow(() -> new IOException(fileName + " is not in " + archive.getFileName()));
					try (InputStream in = zip.getInputStream(entry)) {
						copyCapped(in, part);
					}
				}
			} else {
				try (InputStream in = new java.io.BufferedInputStream(Files.newInputStream(archive));
				     var out = Files.newOutputStream(part)) {
					if (!ru.deelter.absolutecinema.sync.TarXz.extract(in, member, out, MAX_MEMBER)) {
						throw new IOException(member + " is not in " + archive.getFileName());
					}
				}
			}
			makeExecutable(part);
			Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} finally {
			Files.deleteIfExists(part);
		}
	}

	public static void makeExecutable(Path file) throws IOException {
		if (!file.getFileName().toString().endsWith(".exe") && !file.toFile().setExecutable(true, true)) {
			throw new IOException("Cannot mark " + file.getFileName() + " executable");
		}
	}

	private static void copyCapped(InputStream in, Path target) throws IOException {
		try (var out = Files.newOutputStream(target)) {
			byte[] buffer = new byte[1 << 16];
			long total = 0;
			for (int read; (read = in.read(buffer)) != -1; ) {
				if ((total += read) > MAX_MEMBER) {
					throw new IOException("Unpacked file is too large");
				}
				out.write(buffer, 0, read);
			}
		}
	}
}
