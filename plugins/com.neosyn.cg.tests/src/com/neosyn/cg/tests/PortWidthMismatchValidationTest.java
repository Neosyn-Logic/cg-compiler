/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_WIDTH_MISMATCH;
import static com.neosyn.cg.validation.IssueCodes.WARN_BUILTIN_PORT_WIDTH_MISMATCH;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.stream.Collectors;

import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.xtext.junit4.validation.AssertableDiagnostics;
import org.eclipse.xtext.junit4.validation.ValidatorTester;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.validation.AbstractValidationDiagnostic;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.validation.BlockingIssueCodes;
import com.neosyn.cg.validation.CgValidator;

/**
 * L3 Generics Tier 3.4 — validation of port-width compatibility on network
 * connections {@code consumer.reads(producer.port)}.
 *
 * Before this check the bytecode sim and the Verilog backend silently
 * zero-extended or truncated a mismatched-width connection, so wiring a 4-bit
 * producer into an 8-bit consumer (e.g. a generic instance specialized to the
 * wrong width) compiled to a latent miscompile. The check runs on the
 * monomorphized DPN, where each port carries its concrete per-instance width,
 * and is therefore equally effective for generic-width ports and fixed-width
 * ports. These tests pin:
 *   - ERR_PORT_WIDTH_MISMATCH fires when connected port widths differ
 *     (both the generic-instance case and the plain fixed-width case);
 *   - it does NOT fire when the widths match.
 * The companion positive fixture is GenPortTest (bytecode + iverilog).
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class PortWidthMismatchValidationTest {

    @Inject
    private ParseHelper<Module> parseHelper;

    @Inject
    private Injector injector;

    private ValidatorTester<CgValidator> validatorTester;

    @Before
    public void setUp() {
        CgValidator validator = injector.getInstance(CgValidator.class);
        validatorTester = new ValidatorTester<>(validator, injector);
    }

    @Test
    public void testGenericWidthMismatchRejected() throws Exception {
        // A 4-bit producer wired into an 8-bit consumer: the same parameterized
        // task specialized to two different widths and wired together.
        Module result = parseHelper.parse(
            "package test;\n" +
            "task Producer { const int W = 8; out push uint<W> o;\n" +
            "  void setup() { o.write((uint<W>) 0); } }\n" +
            "task Consumer { const int W = 8; in push uint<W> i;\n" +
            "  void setup() { uint<W> v = i.read; } }\n" +
            "network N {\n" +
            "  p = new Producer({W: 4});\n" +
            "  c = new Consumer({W: 8});\n" +
            "  c.reads(p.o);\n" +
            "}\n"
        );
        assertNotNull(result);
        assertTrue("No parse errors", result.eResource().getErrors().isEmpty());

        List<Diagnostic> errors = errorsWithCode(result, ERR_PORT_WIDTH_MISMATCH);
        assertFalse("Expected width-mismatch sentinel on a 4-bit -> 8-bit connection",
            errors.isEmpty());
        assertTrue("Message should report both widths",
            errors.get(0).getMessage().contains("4-bit")
                && errors.get(0).getMessage().contains("8-bit"));
    }

    @Test
    public void testGenericWidthMatchAccepted() throws Exception {
        // Both instances specialized to 8 bits: matched widths, no error.
        Module result = parseHelper.parse(
            "package test;\n" +
            "task Producer { const int W = 8; out push uint<W> o;\n" +
            "  void setup() { o.write((uint<W>) 0); } }\n" +
            "task Consumer { const int W = 8; in push uint<W> i;\n" +
            "  void setup() { uint<W> v = i.read; } }\n" +
            "network N {\n" +
            "  p = new Producer({W: 8});\n" +
            "  c = new Consumer({W: 8});\n" +
            "  c.reads(p.o);\n" +
            "}\n"
        );
        assertNotNull(result);
        assertTrue("No parse errors", result.eResource().getErrors().isEmpty());

        assertTrue("Width-matched connection must not fire the mismatch sentinel",
            errorsWithCode(result, ERR_PORT_WIDTH_MISMATCH).isEmpty());
    }

    @Test
    public void testFixedWidthMismatchRejected() throws Exception {
        // The check is not generics-specific: a plain u8 -> uint<4> connection is
        // just as silent a miscompile and must also be flagged.
        Module result = parseHelper.parse(
            "package test;\n" +
            "task Producer { out push u8 o; void setup() { o.write(0); } }\n" +
            "task Consumer { in push uint<4> i; void setup() { uint<4> v = i.read; } }\n" +
            "network N {\n" +
            "  p = new Producer();\n" +
            "  c = new Consumer();\n" +
            "  c.reads(p.o);\n" +
            "}\n"
        );
        assertNotNull(result);
        assertTrue("No parse errors", result.eResource().getErrors().isEmpty());

        assertFalse("Expected width-mismatch sentinel on an 8-bit -> 4-bit connection",
            errorsWithCode(result, ERR_PORT_WIDTH_MISMATCH).isEmpty());
    }

    @Test
    public void testFixedWidthMatchAccepted() throws Exception {
        // Plain u8 -> u8: matched, no error.
        Module result = parseHelper.parse(
            "package test;\n" +
            "task Producer { out push u8 o; void setup() { o.write(0); } }\n" +
            "task Consumer { in push u8 i; void setup() { u8 v = i.read; } }\n" +
            "network N {\n" +
            "  p = new Producer();\n" +
            "  c = new Consumer();\n" +
            "  c.reads(p.o);\n" +
            "}\n"
        );
        assertNotNull(result);
        assertTrue("No parse errors", result.eResource().getErrors().isEmpty());

        assertTrue("A width-matched fixed-width connection must not fire the sentinel",
            errorsWithCode(result, ERR_PORT_WIDTH_MISMATCH).isEmpty());
    }

    // ---------------------------------------------------------------- TRAPS T316
    // A built-in end used to be skipped (its IR port carries the library's baked default width).
    // It is now measured with BuiltinPortTypeResolver.knownPortWidth: a mismatch is a WARNING
    // (founder's call pending), a correct design stays silent.

    private static final String MUL_SRC =
        "  src = new task { out sync ready int<32> a; out sync ready int<32> b;\n" +
        "    void setup() { a.write(3); b.write(4); } };\n";

    @Test
    public void testBuiltinMultiplyProductIntoNarrowerReaderWarns() throws Exception {
        // the T316 live case: Multiply width 32 -> p is int<64>, read as int<48>
        Module result = parse(
            "network N {\n" + MUL_SRC +
            "  mul = new std.math.Multiply({width: 32});\n" +
            "  mul.reads(src.a, src.b);\n" +
            "  snk = new task { in sync ready int<48> p; out push int<48> y;\n" +
            "    void loop() { y.write(p.read()); } };\n" +
            "  snk.reads(mul.p);\n" +
            "}\n");
        List<Diagnostic> warnings = withCode(result, WARN_BUILTIN_PORT_WIDTH_MISMATCH, Diagnostic.WARNING);
        assertEquals(warnings.toString(), 1, warnings.size());
        String message = warnings.get(0).getMessage();
        assertTrue(message, message.contains("'mul.p' (64-bit)") && message.contains("'snk.p' (48-bit)"));
        assertTrue(message, message.contains("2 * width"));
        // a warning: it neither blocks generate nor reuses the blocking code
        assertTrue(errorsWithCode(result, ERR_PORT_WIDTH_MISMATCH).isEmpty());
        assertFalse(BlockingIssueCodes.CODES.contains(WARN_BUILTIN_PORT_WIDTH_MISMATCH));
    }

    @Test
    public void testBuiltinMultiplyOperandWiderThanWidthWarns() throws Exception {
        Module result = parse(
            "network N {\n" + MUL_SRC +
            "  mul = new std.math.Multiply({width: 16});\n" +
            "  mul.reads(src.a, src.b);\n" +
            "  snk = new task { in sync ready int<32> p; out push int<32> y;\n" +
            "    void loop() { y.write(p.read()); } };\n" +
            "  snk.reads(mul.p);\n" +
            "}\n");
        // a and b: 32 -> 16; p (2 * 16 = 32) -> int<32> is right
        List<Diagnostic> warnings = withCode(result, WARN_BUILTIN_PORT_WIDTH_MISMATCH, Diagnostic.WARNING);
        assertEquals(warnings.toString(), 2, warnings.size());
    }

    @Test
    public void testBuiltinCorrectWidthsAreSilent() throws Exception {
        // the resolver's derived widths: default Multiply 32 -> 64, width 16 -> 32, Divide 16,
        // a width-8 FIFO (the T256 control: its IR din/dout are 32 whatever `width`)
        Module result = parse(
            "network N {\n" +
            "  src = new task { out sync ready int<32> a; out sync ready int<32> b;\n" +
            "    out sync ready int<16> c; out sync ready int<16> d;\n" +
            "    out sync ready int<16> e; out sync ready int<16> f; out push u8 g;\n" +
            "    void setup() { a.write(1); b.write(2); c.write(3); d.write(4); e.write(5); f.write(6); g.write(7); } };\n" +
            "  m32 = new std.math.Multiply(); m32.reads(src.a, src.b);\n" +
            "  m16 = new std.math.Multiply({width: 16}); m16.reads(src.c, src.d);\n" +
            "  d16 = new std.math.Divide({width: 16}); d16.reads(src.e, src.f);\n" +
            "  fifo = new std.fifo.SynchronousFIFO({size: 8, width: 8}); fifo.reads(src.g);\n" +
            "  snk = new task { in sync ready int<64> p64; in sync ready int<32> p32; in sync ready int<16> q;\n" +
            "    in stream u8 h; out push int<64> y;\n" +
            "    void loop() { y.write(p64.read() + p32.read() + q.read() + h.read()); } };\n" +
            "  snk.reads(m32.p, m16.p, d16.q, fifo.dout);\n" +
            "}\n");
        assertTrue(withCode(result, WARN_BUILTIN_PORT_WIDTH_MISMATCH, Diagnostic.WARNING).toString(),
            withCode(result, WARN_BUILTIN_PORT_WIDTH_MISMATCH, Diagnostic.WARNING).isEmpty());
        assertTrue(errorsWithCode(result, ERR_PORT_WIDTH_MISMATCH).isEmpty());
    }

    @Test
    public void testBuiltinFifoFedWiderProducerWarns() throws Exception {
        Module result = parse(
            "network N {\n" +
            "  fifo = new std.fifo.SynchronousFIFO({size: 8, width: 8});\n" +
            "  p = new task { out push u16 dout; u16 n = 0; void loop() { n++; dout.write(n); } };\n" +
            "  c = new task { in stream u8 din; out push u8 q; void loop() { q.write(din.read()); } };\n" +
            "  fifo.reads(p.dout);\n" +
            "  c.reads(fifo.dout);\n" +
            "}\n");
        List<Diagnostic> warnings = withCode(result, WARN_BUILTIN_PORT_WIDTH_MISMATCH, Diagnostic.WARNING);
        assertEquals(warnings.toString(), 1, warnings.size());
        assertTrue(warnings.get(0).getMessage(), warnings.get(0).getMessage().contains("'p.dout' (16-bit)")
            && warnings.get(0).getMessage().contains("'fifo.din' (8-bit)"));
    }

    // =========================================================================

    private Module parse(String network) throws Exception {
        Module result = parseHelper.parse("package test;\n" + network);
        assertNotNull(result);
        assertTrue("Parse errors: " + result.eResource().getErrors(), result.eResource().getErrors().isEmpty());
        return result;
    }

    private List<Diagnostic> errorsWithCode(Module module, String code) {
        return withCode(module, code, Diagnostic.ERROR);
    }

    private List<Diagnostic> withCode(Module module, String code, int severity) {
        AssertableDiagnostics diagnostics = validatorTester.validate(module);
        return diagnostics.getDiagnostic().getChildren().stream()
            .filter(d -> d.getSeverity() == severity)
            .filter(d -> d instanceof AbstractValidationDiagnostic
                && code.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
            .collect(Collectors.toList());
    }
}
