package de.soderer.servermanagement.check;

import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Release version for the version paths "json-max:" and "yaml-max:", e.g. "26.2.7" or "25.3.6-hotfix40".
 * <ul>
 * <li>Numeric parts are compared as numbers ("25.4.10" &gt; "25.4.9"), missing parts count as 0 ("1.2" == "1.2.0")</li>
 * <li>A hotfix is a post release, so "25.3.6-hotfix2" &gt; "25.3.6-hotfix1" &gt; "25.3.6"</li>
 * <li>All other qualifiers (SNAPSHOT, feature, delivery, release, main, ...) and the placeholder "0.0.0" are no release
 * versions and are ignored</li>
 * </ul>
 */
public final class ReleaseVersion implements Comparable<ReleaseVersion> {
	private static final Pattern RELEASE_PATTERN = Pattern.compile("v?(\\d+(?:\\.\\d+)*)(?:-hotfix(\\d+))?", Pattern.CASE_INSENSITIVE);

	private final String text;
	private final long[] numbers;
	private final long hotfix;

	private ReleaseVersion(final String text, final long[] numbers, final long hotfix) {
		this.text = text;
		this.numbers = numbers;
		this.hotfix = hotfix;
	}

	/**
	 * @return the release version, or null if the text is no release version
	 */
	public static ReleaseVersion parse(final String versionText) {
		if (versionText == null) {
			return null;
		}
		final String trimmedText = versionText.trim();
		final Matcher matcher = RELEASE_PATTERN.matcher(trimmedText);
		if (!matcher.matches()) {
			return null;
		}
		try {
			final long[] numbers = Arrays.stream(matcher.group(1).split("\\.")).mapToLong(Long::parseLong).toArray();
			if (Arrays.stream(numbers).allMatch(number -> number == 0)) {
				// "0.0.0" is used as placeholder version of branch builds
				return null;
			}
			final long hotfix = matcher.group(2) == null ? 0 : Long.parseLong(matcher.group(2));
			return new ReleaseVersion(trimmedText, numbers, hotfix);
		} catch (@SuppressWarnings("unused") final NumberFormatException e) {
			// Number too large for long
			return null;
		}
	}

	@Override
	public int compareTo(final ReleaseVersion other) {
		final int length = Math.max(numbers.length, other.numbers.length);
		for (int i = 0; i < length; i++) {
			final long thisPart = i < numbers.length ? numbers[i] : 0;
			final long otherPart = i < other.numbers.length ? other.numbers[i] : 0;
			if (thisPart != otherPart) {
				return Long.compare(thisPart, otherPart);
			}
		}
		return Long.compare(hotfix, other.hotfix);
	}

	@Override
	public boolean equals(final Object other) {
		return other instanceof final ReleaseVersion otherVersion && compareTo(otherVersion) == 0;
	}

	@Override
	public int hashCode() {
		// Trailing zero parts must not change the hash, because "1.2" equals "1.2.0"
		int lastNonZeroIndex = numbers.length - 1;
		while (lastNonZeroIndex >= 0 && numbers[lastNonZeroIndex] == 0) {
			lastNonZeroIndex--;
		}
		return 31 * Arrays.hashCode(Arrays.copyOf(numbers, lastNonZeroIndex + 1)) + Long.hashCode(hotfix);
	}

	/**
	 * @return the original version text
	 */
	@Override
	public String toString() {
		return text;
	}
}
