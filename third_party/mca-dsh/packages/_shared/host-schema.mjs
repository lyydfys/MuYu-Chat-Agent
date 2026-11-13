/**
 * Host value-schema normalisation, shared by every generator.
 *
 * WHY THIS EXISTS
 *
 * A device run of the real registrar rejected four of the five packages with
 *
 *     unsupported JSON schema: schema.required is not supported by the value schema DSL
 *
 * The recorded output schemas carry `required` - both per property (`ok: { type: "boolean", required: true }`) and, in
 * some families, as an array. DSH's value schema DSL has no such keyword, so the whole registration is refused and the tool
 * family never appears to the model.
 *
 * WHAT IS REMOVED, AND WHAT IS NOT
 *
 * Only the `required` keyword is dropped. Every declared field, its `type`, its `description`, `additionalProperties` and
 * the nesting all survive, so the field set a caller can rely on is unchanged - which is what hard-lock 3.1 requires. The
 * constraint that a field is always present is enforced by the package's result builder, which constructs every response
 * field by field from an allow-list derived from the same schema.
 *
 * The second normalisation is the parameter map: DSH reads `parameters` as a map of parameter name -> value schema, so a
 * JSON-Schema wrapper (`{ type: "object", properties: {...} }`) at that position is unwrapped to its `properties`.
 */

/** Returns the schema with every `required` keyword removed, recursively. Input is not mutated. */
export function withoutUnsupportedKeywords(schema) {
  if (Array.isArray(schema)) return schema.map(withoutUnsupportedKeywords);
  if (schema === null || typeof schema !== "object") return schema;
  const out = {};
  for (const [key, value] of Object.entries(schema)) {
    if (key === "required") continue;
    out[key] = withoutUnsupportedKeywords(value);
  }
  return out;
}

/** Unwraps a JSON-Schema object wrapper so `parameters` is the map DSH expects. */
export function asParameterMap(parameters) {
  const value = parameters || {};
  const wrapped =
    value !== null &&
    typeof value === "object" &&
    value.type === "object" &&
    value.properties !== null &&
    typeof value.properties === "object";
  return wrapped ? value.properties : value;
}

/** Count how many `required` keywords a schema carried, so a caller can report what it removed. */
export function countRequired(schema) {
  if (Array.isArray(schema)) return schema.reduce((sum, item) => sum + countRequired(item), 0);
  if (schema === null || typeof schema !== "object") return 0;
  let total = 0;
  for (const [key, value] of Object.entries(schema)) {
    if (key === "required") total += 1;
    else total += countRequired(value);
  }
  return total;
}
