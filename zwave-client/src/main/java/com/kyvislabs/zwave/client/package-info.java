/**
 * Client for Z-Wave JS Server, the websocket API that zwave-js-ui exposes. No Ignition dependency.
 *
 * <p>JSON rule: node ids and the home id are integers that fit in {@code long}. Values,
 * {@code property} and {@code propertyKey} can be any JSON type (number, string, boolean, object,
 * array, null), so they are kept as gson {@code JsonElement} and only mapped to Ignition types in
 * the gateway module, using the value's {@code metadata.type}.
 */
package com.kyvislabs.zwave.client;
