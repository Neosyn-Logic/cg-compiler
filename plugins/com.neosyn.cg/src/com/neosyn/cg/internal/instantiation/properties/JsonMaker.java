/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.instantiation.properties;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.neosyn.cg.cg.Array;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.Element;
import com.neosyn.cg.cg.Null;
import com.neosyn.cg.cg.Obj;
import com.neosyn.cg.cg.Pair;
import com.neosyn.cg.cg.Primitive;
import com.neosyn.cg.cg.util.CgSwitch;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.ErrorMarker;
import com.neosyn.cg.validation.IssueCodes;
import com.neosyn.cg.validation.WarningAllow;
import com.neosyn.core.IProperties;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.ir.util.ValueUtil;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Transforms the Javascript-like syntax of properties to pure JSON. */
public class JsonMaker extends CgSwitch<JsonElement> {

	private Entity entity;

	private IInstantiator instantiator;

	private Map<JsonElement, ErrorMarker> mapping;

	/** Outputs whose test vector carries {@code // cg-allow tooManyWrites}. */
	private JsonArray testAllow = new JsonArray();

	/**
	 * Creates a maker.
	 *
	 * @param instantiator
	 *            evaluates the expressions in the properties
	 * @param entity
	 *            the entity the expressions are evaluated in
	 */
	public JsonMaker(IInstantiator instantiator, Entity entity) {
		mapping = new IdentityHashMap<>();
		this.instantiator = instantiator;
		this.entity = entity;
	}

	@Override
	public JsonArray caseArray(Array array) {
		JsonArray jsonArray = new JsonArray();
		mapping.put(jsonArray, new ErrorMarker(array));
		for (Element element : array.getElements()) {
			jsonArray.add(doSwitch(element));
		}
		return jsonArray;
	}

	@Override
	public JsonPrimitive caseCgExpression(CgExpression expression) {
		Object value = instantiator.evaluate(entity, expression);
		JsonPrimitive primitive;
		if (ValueUtil.isBool(value)) {
			primitive = new JsonPrimitive((Boolean) value);
		} else if (ValueUtil.isFloat(value) || ValueUtil.isInt(value)) {
			primitive = new JsonPrimitive((Number) value);
		} else if (ValueUtil.isString(value)) {
			primitive = new JsonPrimitive((String) value);
		} else {
			return null;
		}

		mapping.put(primitive, new ErrorMarker(expression));
		return primitive;
	}

	@Override
	public JsonNull caseNull(Null nullNode) {
		return JsonNull.INSTANCE;
	}

	@Override
	public JsonObject caseObj(Obj obj) {
		JsonObject jsonObj = new JsonObject();
		mapping.put(jsonObj, new ErrorMarker(obj));
		boolean testBlock = obj.eContainer() instanceof Pair parent && "test".equals(parent.getKey());
		List<WarningAllow.Pragma> pragmas = testBlock ? WarningAllow.pragmas(obj) : Collections.emptyList();
		for (Pair pair : obj.getMembers()) {
			if (testBlock && WarningAllow.isAllowed(pragmas, IssueCodes.WARN_TOO_MANY_WRITES, pair, null, -1)) {
				testAllow.add(pair.getKey());
			}
			Element value = pair.getValue();
			if (value != null) {
				String key = pair.getKey();
				jsonObj.add(key, doSwitch(value));
			}
		}
		return jsonObj;
	}

	@Override
	public JsonElement casePrimitive(Primitive primitive) {
		return doSwitch(primitive.getValue());
	}

	/**
	 * Returns the error marker that corresponds to the given JSON element.
	 * 
	 * @param element
	 *            a JSON element
	 * @return an error marker
	 */
	public ErrorMarker getMapping(JsonElement element) {
		return mapping.get(element);
	}

	/**
	 * Transforms the given object to JSON.
	 * 
	 * @param obj
	 *            an object
	 * @return a JSON object
	 */
	public JsonObject toJson(Obj obj) {
		JsonObject json = (JsonObject) doSwitch(obj);
		if (testAllow.size() > 0) {
			json.add(IProperties.PROP_TEST_ALLOW, testAllow);
		}
		return json;
	}

}
