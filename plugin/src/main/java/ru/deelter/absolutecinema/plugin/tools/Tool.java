package ru.deelter.absolutecinema.plugin.tools;

/** External programs the server runs. */
public enum Tool {
	FFMPEG("ffmpeg", "-version"),
	YT_DLP("yt-dlp", "--version"),
	/** JavaScript runtime yt-dlp needs to read YouTube's player code. */
	DENO("deno", "--version");

	private final String command;
	private final String versionFlag;

	Tool(String command, String versionFlag) {
		this.command = command;
		this.versionFlag = versionFlag;
	}

	public String command() {
		return command;
	}

	public String versionFlag() {
		return versionFlag;
	}
}
