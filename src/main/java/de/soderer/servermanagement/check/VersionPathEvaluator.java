package de.soderer.servermanagement.check;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;

import org.w3c.dom.Document;
import org.xml.sax.InputSource;

import de.soderer.json.JsonNode;
import de.soderer.json.JsonReader;
import de.soderer.json.JsonValueBoolean;
import de.soderer.json.JsonValueInteger;
import de.soderer.json.JsonValueNumber;
import de.soderer.json.JsonValueString;
import de.soderer.json.path.JsonPath;
import de.soderer.yaml.YamlReader;
import de.soderer.yaml.YamlToJsonConverter;
import de.soderer.yaml.data.YamlDocument;
import de.soderer.servermanagement.http.HttpAccess;
import de.soderer.utilities.PropertiesReader;
import de.soderer.utilities.Utilities;

/**
 * Extracts a version from the data of a version location by the version path:
 * <ul>
 * <li>"json:&lt;JSON path&gt;", e.g. "json:$.versionData[?(@.name=='nexInsure')].version"</li>
 * <li>"json-max:&lt;JSON path&gt;": highest release version of all matches</li>
 * <li>"yaml:&lt;YAML path&gt;": YAML path (JSON path syntax, like YamlReader.readUpToPath) applied to a YAML
 * document</li>
 * <li>"yaml-max:&lt;YAML path&gt;": highest release version of all matches in a YAML document, e.g.
 * "yaml-max:$.entries.*[?(@.name=='cssch-cid')].version" for a Helm repository index.yaml</li>
 * <li>"xml:&lt;XPath&gt;"</li>
 * <li>"regex:&lt;regex&gt;" (complete match)</li>
 * <li>"regex(&lt;group&gt;):&lt;regex&gt;", e.g. "regex(1): version: (.*)"</li>
 * <li>"properties:&lt;property name&gt;"</li>
 * </ul>
 */
public final class VersionPathEvaluator {
	private VersionPathEvaluator() {
		// Utility class
	}

	/**
	 * True for the JSON paths "json:..." and "json-max:...", which are requested with "Content-Type: application/json"
	 * from login locations
	 */
	public static boolean isJsonPath(final String path) {
		if (path == null) {
			return false;
		}
		final String lowerCasePath = path.toLowerCase();
		return lowerCasePath.startsWith("json:") || lowerCasePath.startsWith("json-max:");
	}

	/**
	 * @return the version text
	 * @throws Exception
	 *             if the path is unsupported or invalid, or nothing matches
	 */
	public static String evaluate(final String data, final String path) throws Exception {
		if (path == null) {
			throw new Exception("Missing version path");
		}
		final String lowerCasePath = path.toLowerCase();
		if (lowerCasePath.startsWith("json:")) {
			// Complete JSON path support (RFC 9535: filters, wildcards, slices, negative indexes, recursive descent,
			// functions) via JsonNode.getDataListByJsonPath on the complete data
			return readFirstValueByJsonPath(data, path.substring(5).trim());
		} else if (lowerCasePath.startsWith("json-max:")) {
			return getHighestReleaseVersion(readJsonData(data), path.substring(9).trim());
		} else if (lowerCasePath.startsWith("yaml:")) {
			return getFirstSimpleValue(readYamlData(data), path.substring(5).trim());
		} else if (lowerCasePath.startsWith("yaml-max:")) {
			return getHighestReleaseVersion(readYamlData(data), path.substring(9).trim());
		} else if (lowerCasePath.startsWith("xml:")) {
			final Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new InputSource(new StringReader(data)));
			return (String) XPathFactory.newInstance().newXPath().evaluate(path.substring(4), document, XPathConstants.STRING);
		} else if (lowerCasePath.startsWith("regex:")) {
			final Matcher matcher = Pattern.compile(path.substring(6)).matcher(data);
			if (matcher.find()) {
				return matcher.group();
			} else {
				throw new Exception("Regex '" + path.substring(6) + "' found no match");
			}
		} else if (lowerCasePath.startsWith("regex(")) {
			// Example: "regex(1): version: (.*)"
			final Pattern regex = Pattern.compile(path.substring(path.indexOf(":") + 1));
			final int group = Integer.parseInt(path.substring(6, path.indexOf(")")));
			final Matcher matcher = regex.matcher(data);
			if (matcher.find()) {
				return matcher.group(group);
			} else {
				throw new Exception("Regex '" + regex.pattern() + "' found no match");
			}
		} else if (lowerCasePath.startsWith("properties:")) {
			final String propertyName = path.substring(11);
			try (PropertiesReader reader = new PropertiesReader(new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8)))) {
				final Map<String, String> propertiesMap = reader.read();
				String propertyValue = propertiesMap.get(propertyName);
				if (propertyValue == null) {
					throw new Exception("Property '" + propertyName + "' not found");
				}
				if (propertyValue.startsWith("\"") && propertyValue.endsWith("\"")) {
					propertyValue = propertyValue.substring(1, propertyValue.length() - 1);
					propertyValue = Utilities.unescapeJavaString(propertyValue);
				}
				return propertyValue;
			}
		} else {
			throw new Exception("Unsupported version path '" + path + "'");
		}
	}

	/**
	 * Reads the complete JSON data and returns the value of the first node matching the JSON path as text, e.g.
	 * "$.versionData[?(@.name=='nexInsure')].version" or "$.versionData[?(match(@.version, '25\\..*'))].version".
	 * Strings, numbers and booleans are accepted as version values.
	 *
	 * @throws Exception
	 *             if the data or path is invalid, nothing matches or the first match is no simple value
	 */
	public static String readFirstValueByJsonPath(final String data, final String jsonPathString) throws Exception {
		return getFirstSimpleValue(readJsonData(data), jsonPathString);
	}

	/**
	 * Reads the complete JSON data as root node (required for paths starting with "$").
	 */
	private static JsonNode readJsonData(final String data) throws Exception {
		try (final JsonReader jsonReader = new JsonReader(new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8)))) {
			// Reads the complete document, already marked as root node
			return jsonReader.read();
		}
	}

	/**
	 * Reads the first document of the YAML data and converts it to JSON data, marked as root node, so the YAML path
	 * (JSON path syntax with filters, wildcards and recursive descent) can be applied.
	 */
	private static JsonNode readYamlData(final String data) throws Exception {
		final YamlDocument yamlDocument;
		try {
			yamlDocument = YamlReader.readDocument(data);
		} catch (final Exception e) {
			throw new Exception("Data is no valid YAML: " + (e.getMessage() != null ? e.getMessage() : e.toString()), e);
		}
		final JsonNode rootNode = YamlToJsonConverter.convert(yamlDocument);
		if (rootNode == null) {
			throw new Exception("YAML data is empty");
		}
		return rootNode.withRootNode(true);
	}

	/**
	 * @return the value of the first node matching the path as text
	 * @throws Exception
	 *             if the path is invalid, nothing matches or the first match is no simple value
	 */
	private static String getFirstSimpleValue(final JsonNode rootNode, final String pathString) throws Exception {
		final List<JsonNode> matches = getMatches(rootNode, pathString);
		final JsonNode firstMatch = matches.get(0);
		final String firstValue = getSimpleValueText(firstMatch);
		if (firstValue == null) {
			throw new Exception("Path '" + pathString + "' found no simple value, but " + firstMatch.getJsonDataType() + " "
					+ HttpAccess.shorten(firstMatch.toString(), 300) + (matches.size() > 1 ? " (" + matches.size() + " matches)" : ""));
		}
		return firstValue;
	}

	/**
	 * Returns the highest release version (see {@link ReleaseVersion}) of all nodes matching the path. Values that are
	 * no release versions (e.g. "26.2.0-SNAPSHOT" or "0.0.0-main") and matches that are no simple values are ignored.
	 *
	 * @throws Exception
	 *             if the path is invalid, nothing matches or no match is a release version
	 */
	private static String getHighestReleaseVersion(final JsonNode rootNode, final String pathString) throws Exception {
		final List<JsonNode> matches = getMatches(rootNode, pathString);
		ReleaseVersion highestVersion = null;
		String firstIgnoredValue = null;
		for (final JsonNode match : matches) {
			final String valueText = getSimpleValueText(match);
			final ReleaseVersion releaseVersion = ReleaseVersion.parse(valueText);
			if (releaseVersion == null) {
				if (firstIgnoredValue == null && valueText != null) {
					firstIgnoredValue = valueText;
				}
			} else if (highestVersion == null || releaseVersion.compareTo(highestVersion) > 0) {
				highestVersion = releaseVersion;
			}
		}
		if (highestVersion == null) {
			throw new Exception("Path '" + pathString + "' found " + matches.size() + " value(s), but no release version"
					+ (firstIgnoredValue != null ? " (e.g. '" + HttpAccess.shorten(firstIgnoredValue, 100) + "')" : ""));
		}
		return highestVersion.toString();
	}

	/**
	 * @return all nodes matching the path, never empty
	 * @throws Exception
	 *             if the path is invalid or nothing matches
	 */
	private static List<JsonNode> getMatches(final JsonNode rootNode, final String pathString) throws Exception {
		final List<JsonNode> matches = rootNode.getDataListByJsonPath(new JsonPath(pathString));
		if (matches.isEmpty()) {
			String hint = "";
			if (pathString.matches(".*\\[\\?\\(.*\\)\\].*\\.[A-Za-z0-9_$-]+\\[\\d+\\]\\s*$")) {
				hint = " (Hint: an index after the field name, like '.version[0]', is applied to the field value, not to the filter result; remove it, the first match is used anyway)";
			}
			throw new Exception("Path '" + pathString + "' found no value" + hint);
		}
		return matches;
	}

	/**
	 * @return the text of a string, number or boolean node, or null for other nodes
	 */
	private static String getSimpleValueText(final JsonNode node) {
		if (node instanceof JsonValueString) {
			return ((JsonValueString) node).getValue();
		} else if (node instanceof JsonValueInteger) {
			return ((JsonValueInteger) node).getValue().toString();
		} else if (node instanceof JsonValueNumber) {
			return ((JsonValueNumber) node).getValue().toString();
		} else if (node instanceof JsonValueBoolean) {
			return ((JsonValueBoolean) node).getValue().toString();
		} else {
			return null;
		}
	}
}
