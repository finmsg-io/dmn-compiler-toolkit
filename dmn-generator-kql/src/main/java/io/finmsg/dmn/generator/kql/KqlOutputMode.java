package io.finmsg.dmn.generator.kql;

/**
 * Output artifact format for {@link DmnKqlGenerator}.
 */
public enum KqlOutputMode {
	/**
	 * Self-contained KQL tabular enrichment query
	 * ({@code <InputTable> | extend ... | project ...}) executable directly in
	 * Azure Data Explorer, Microsoft Fabric Real-Time Intelligence, and Microsoft
	 * Sentinel.
	 */
	TABULAR_QUERY,

	/**
	 * Deployable ADX/Fabric stored function DDL ({@code .create-or-alter function
	 * with (folder=..., docstring=...) <Name>(T:(...)) { ... }}) embedding model
	 * governance metadata and canonical {@code DMNIR v1.0} SHA-256 digest.
	 */
	STORED_FUNCTION
}
