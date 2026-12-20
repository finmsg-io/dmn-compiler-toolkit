package io.finmsg.dmn.integration.kafkastreams;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.protobuf.DescriptorProtos;
import com.google.protobuf.Descriptors;
import com.google.protobuf.DynamicMessage;
import com.google.protobuf.ListValue;
import com.google.protobuf.NullValue;
import com.google.protobuf.Struct;
import com.google.protobuf.Value;
import java.math.BigDecimal;
import java.util.Map;
import org.apache.avro.Conversions;
import org.apache.avro.LogicalTypes;
import org.apache.avro.Schema;
import org.apache.avro.SchemaBuilder;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericFixed;
import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.Test;

/**
 * Targeted regression tests for v1.6.0 audit findings in
 * {@link DmnProtobufRecordCodec} and {@link DmnAvroRecordCodec}.
 */
class DmnCodecAuditRegressionTest {

	@Test
	void proto3DefaultScalarsArePreservedInsteadOfBecomingNull() throws Exception {
		DescriptorProtos.FileDescriptorProto fileProto = DescriptorProtos.FileDescriptorProto.newBuilder()
				.setName("audit_defaults.proto").setSyntax("proto3").setPackage("audit")
				.addMessageType(DescriptorProtos.DescriptorProto.newBuilder().setName("AccountEvent")
						.addField(DescriptorProtos.FieldDescriptorProto.newBuilder().setName("active").setNumber(1)
								.setLabel(DescriptorProtos.FieldDescriptorProto.Label.LABEL_OPTIONAL)
								.setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_BOOL))
						.addField(DescriptorProtos.FieldDescriptorProto.newBuilder().setName("count").setNumber(2)
								.setLabel(DescriptorProtos.FieldDescriptorProto.Label.LABEL_OPTIONAL)
								.setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_INT32))
						.addField(DescriptorProtos.FieldDescriptorProto.newBuilder().setName("label").setNumber(3)
								.setLabel(DescriptorProtos.FieldDescriptorProto.Label.LABEL_OPTIONAL)
								.setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_STRING))
						.addOneofDecl(DescriptorProtos.OneofDescriptorProto.newBuilder().setName("_opt_score"))
						.addField(DescriptorProtos.FieldDescriptorProto.newBuilder().setName("opt_score").setNumber(4)
								.setLabel(DescriptorProtos.FieldDescriptorProto.Label.LABEL_OPTIONAL)
								.setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_INT32).setProto3Optional(true)
								.setOneofIndex(0)))
				.build();

		Descriptors.FileDescriptor fd = Descriptors.FileDescriptor.buildFrom(fileProto,
				new Descriptors.FileDescriptor[0]);
		Descriptors.Descriptor desc = fd.findMessageTypeByName("AccountEvent");

		// All proto3 scalar fields at default values (false, 0, ""), proto3 optional
		// field unset
		DynamicMessage msg = DynamicMessage.newBuilder(desc).setField(desc.findFieldByName("active"), false)
				.setField(desc.findFieldByName("count"), 0).setField(desc.findFieldByName("label"), "").build();

		Map<String, Object> decoded = DmnProtobufRecordCodec.forProtoFieldNames().decodeInputs(msg);
		assertThat(decoded).containsEntry("active", false).containsEntry("count", BigDecimal.ZERO)
				.containsEntry("label", "").doesNotContainKey("opt_score");
	}

	@Test
	void dynamicProtobufStructMatchesGeneratedStructDecoding() throws Exception {
		Struct generated = Struct.newBuilder().putFields("amount", Value.newBuilder().setNumberValue(12.0).build())
				.putFields("empty", Value.newBuilder().setNullValue(NullValue.NULL_VALUE).build())
				.putFields("flag", Value.newBuilder().setBoolValue(true).build())
				.putFields("items",
						Value.newBuilder()
								.setListValue(ListValue.newBuilder().addValues(Value.newBuilder().setNumberValue(1.0))
										.addValues(Value.newBuilder().setStringValue("two"))
										.addValues(Value.newBuilder().setNullValue(NullValue.NULL_VALUE)))
								.build())
				.putFields("nested",
						Value.newBuilder().setStructValue(
								Struct.newBuilder().putFields("inner", Value.newBuilder().setStringValue("ok").build()))
								.build())
				.build();

		DynamicMessage dynamic = DynamicMessage.parseFrom(Struct.getDescriptor(), generated.toByteArray());
		DmnProtobufRecordCodec<com.google.protobuf.MessageOrBuilder> codec = DmnProtobufRecordCodec
				.forProtoFieldNames();

		Map<String, Object> fromGenerated = codec.decodeInputs(generated);
		Map<String, Object> fromDynamic = codec.decodeInputs(dynamic);

		assertThat(fromDynamic).isEqualTo(fromGenerated);
		assertThat(fromDynamic.get("amount")).isEqualTo(BigDecimal.valueOf(12.0));
		assertThat(fromDynamic).containsKey("empty");
		assertThat(fromDynamic.get("empty")).isNull();
		assertThat(fromDynamic.get("flag")).isEqualTo(true);
		assertThat(fromDynamic.get("items")).isEqualTo(java.util.Arrays.asList(BigDecimal.valueOf(1.0), "two", null));
		assertThat(fromDynamic.get("nested")).isEqualTo(Map.of("inner", "ok"));
	}

	@Test
	void avroFixedDecimalUnionMatchesExactFixedSchemaNameAndScale() {
		Schema fixedScale1 = LogicalTypes.decimal(10, 1)
				.addToSchema(Schema.createFixed("AmountScale1", null, "io.finmsg.audit", 8));
		Schema fixedScale2 = LogicalTypes.decimal(10, 2)
				.addToSchema(Schema.createFixed("AmountScale2", null, "io.finmsg.audit", 8));

		Schema union = Schema.createUnion(Schema.create(Schema.Type.NULL), fixedScale1, fixedScale2);
		Schema recordSchema = SchemaBuilder.record("Payment").namespace("io.finmsg.audit").fields().name("amount")
				.type(union).withDefault(null).endRecord();

		GenericFixed raw123 = new Conversions.DecimalConversion().toFixed(new BigDecimal("1.23"), fixedScale2,
				LogicalTypes.decimal(10, 2));
		GenericRecord record = new GenericData.Record(recordSchema);
		record.put("amount", raw123);

		Map<String, Object> decoded = DmnAvroRecordCodec.instance().decodeInputs(record);
		assertThat((BigDecimal) decoded.get("amount")).isEqualByComparingTo(new BigDecimal("1.23"));
	}
}
