/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.Diagnostician;
import org.eclipse.xtext.Constants;
import org.eclipse.xtext.util.CancelIndicator;
import org.eclipse.xtext.util.IAcceptor;
import org.eclipse.xtext.validation.CheckMode;
import org.eclipse.xtext.validation.CheckType;
import org.eclipse.xtext.validation.EValidatorRegistrar;
import org.eclipse.xtext.validation.Issue;
import org.eclipse.xtext.validation.ResourceValidatorImpl;

import com.google.inject.Inject;
import com.google.inject.Provider;
import com.google.inject.Singleton;
import com.google.inject.name.Named;
import com.neosyn.cg.validation.CgValidator;
import com.neosyn.cg.validation.BlockingIssueCodes;

import org.eclipse.xtext.diagnostics.Severity;
import org.eclipse.xtext.workspace.IProjectConfig;
import org.eclipse.xtext.workspace.ISourceFolder;
import org.eclipse.xtext.workspace.ProjectConfigAdapter;
import java.nio.file.Paths;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.eclipse.emf.common.util.URI;
import com.neosyn.cg.validation.ValidationContextKeys;

/**
 * Makes the live editor run the declarative {@link CgValidator} (@Checks:
 * type/width mismatch, port-width, generic-arg, network connectivity, duplicate
 * names, …), not just the parser's syntax errors.
 *
 * <p>Root cause this fixes: the stock {@link ResourceValidatorImpl} path never
 * actually runs the language-specific {@code @Check}s on the C⏚ model (the
 * validation context routing drops {@code CURRENT_LANGUAGE_NAME}), so a
 * {@code u64} assigned to a {@code u32}, a port-width mismatch, an unknown
 * generic arg, etc. never squiggled live — only syntax errors did. The CLI
 * {@code generate}/{@code simulate} path works because it drives a
 * language-aware {@link Diagnostician} directly.
 *
 * <p>Fix: do the same here. We keep the framework's syntax/link validation
 * (via {@code super.validate}) and, on a NORMAL pass, additionally run a
 * {@link Diagnostician} built over a registry that maps {@code CgPackage} to
 * {@code CgValidator}, with {@code CURRENT_LANGUAGE_NAME} injected into the
 * context — exactly what the command path does. Its EMF diagnostics are turned
 * into positioned Xtext {@link Issue}s with the framework's own converter
 * ({@code issueFromEValidatorDiagnostic}), so squiggles land on the right span.
 *
 * <p>Perf: a C⏚ {@code module} is a single source file, so the {@code
 * checkModule} instantiation this triggers is per-file; and we only run it on
 * NORMAL validations (not the FAST pass fired on every keystroke), so typing
 * stays responsive. Best-effort throughout — any failure falls back to the
 * stock (syntax-only) behaviour rather than breaking editor validation.
 */
@Singleton
public class CgResourceValidator extends ResourceValidatorImpl {

    @Inject
    private Provider<EValidatorRegistrar> registrarProvider;

    @Inject
    private Provider<CgValidator> validatorProvider;

    @Inject
    @Named(Constants.LANGUAGE_NAME)
    private String languageName;

    /**
     * @Check issue codes that stay hard ERRORs in the editor: the SAME list that blocks a CLI build.
     * Every other validator ERROR (chiefly the idiomatic narrowing the sim/Verilog backends truncate
     * correctly -- e.g. a u9->u8 increment or a u64->u32 multiply low-word) is demoted to a WARNING,
     * exactly as on the CLI. This was a copy of the CLI's list until TRAPS T4 (2026-10-19): it had
     * stopped at 4 codes, so the editor showed an impossible cast or an untyped port as a yellow
     * warning that the CLI refused to build.
     */
    private static final Set<String> BLOCKING_ISSUE_CODES = BlockingIssueCodes.CODES;

    private volatile Diagnostician cgDiagnostician;
    private volatile boolean built = false;

    @Override
    public List<Issue> validate(Resource resource, CheckMode mode, CancelIndicator monitor) {
        // The extension's copy of a built-in model (builtin-cg/Mem.cg ...), opened by go-to-definition or the
        // Network View: a read-only view of what the compiler loads from its jar, unchecked there. Checked as
        // user code it showed 12 errors ("The variable size must have an initial value ...").
        if (isBuiltinModelCopy(resource.getURI())) {
            return new ArrayList<>();
        }
        List<Issue> issues = new ArrayList<>(super.validate(resource, mode, monitor));
        Predicate<URI> notCompiled = notCompiledIn(resource);

        // Only run the (heavier) declarative @Checks on a NORMAL pass — the FAST
        // pass fires on every keystroke and is meant to stay cheap.
        if (mode == null || !mode.shouldCheck(CheckType.NORMAL)) {
            return issues;
        }

        Diagnostician diagnostician = getCgDiagnostician();
        if (diagnostician == null || resource.getContents().isEmpty()) {
            return issues;
        }
        try {
            final List<Issue> extra = new ArrayList<>();
            IAcceptor<Issue> acceptor = extra::add;
            for (EObject root : resource.getContents()) {
                // Use the 3-arg validate with our own BasicDiagnostic + context.
                // The 1-arg Diagnostician.validate(EObject) builds its root via an
                // EMF resource-bundle string ("_UI_DiagnosticRoot_diagnostic") that
                // is absent from the shaded standalone jar and throws
                // MissingResourceException (mirrors ValidationHelper).
                org.eclipse.emf.common.util.BasicDiagnostic chain =
                        new org.eclipse.emf.common.util.BasicDiagnostic();
                Map<Object, Object> context = diagnostician.createDefaultContext();
                if (notCompiled != null) {
                    context.put(ValidationContextKeys.NOT_COMPILED, notCompiled);
                }
                diagnostician.validate(root, chain, context);
                for (Diagnostic child : chain.getChildren()) {
                    issueFromEValidatorDiagnostic(child, acceptor);
                }
            }
            // Avoid duplicating anything super already reported (same line+message).
            for (Issue e : extra) {
                // Demote non-blocking @Check ERRORs to WARNINGs (CLI policy), so
                // idiomatic narrowing doesn't turn valid designs red. An UNCODED error is
                // demoted too, as the CLI does (ValidationHelper). The null test is load-bearing:
                // CODES is a Set.of, whose contains(null) THROWS -- one uncoded error ("missing
                // test values for port", from the properties checker) dropped EVERY @Check issue
                // of its file in the editor, T330's "this test checks nothing" and T244 included.
                if (e.getSeverity() == Severity.ERROR
                        && (e.getCode() == null || !BLOCKING_ISSUE_CODES.contains(e.getCode()))
                        && e instanceof Issue.IssueImpl) {
                    ((Issue.IssueImpl) e).setSeverity(Severity.WARNING);
                }
                boolean dup = false;
                for (Issue s : issues) {
                    if (s.getLineNumber() != null && s.getLineNumber().equals(e.getLineNumber())
                            && s.getMessage() != null && s.getMessage().equals(e.getMessage())) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) {
                    issues.add(e);
                }
            }
            if (notCompiled != null && notCompiled.test(resource.getURI())) {
                issues.add(notCompiledWarning(resource.getURI()));
            }
        } catch (Exception e) {
            ServerUtils.debugLog("[CgResourceValidator] @Check pass failed (falling back to syntax-only): "
                    + e); // e, not getMessage(): an NPE logged as "null"
        }
        return issues;
    }

    /**
     * True for a file of the workspace the CLI does not compile ({@link ServerUtils#isCompiledBelow}, asked of
     * the source folder holding it): the editor indexes it only because it is open. Null outside a project.
     */
    private static Predicate<URI> notCompiledIn(Resource resource) {
        ProjectConfigAdapter adapter = resource.getResourceSet() == null ? null
                : ProjectConfigAdapter.findInEmfObject(resource.getResourceSet());
        IProjectConfig project = adapter == null ? null : adapter.getProjectConfig();
        if (project == null) {
            return null;
        }
        return uri -> {
            if (uri == null || !uri.isFile()) {
                return false;
            }
            ISourceFolder folder = project.findSourceFolderContaining(uri);
            if (folder == null || folder.getPath() == null || !folder.getPath().isFile()) {
                return false;
            }
            try {
                return !ServerUtils.isCompiledBelow(Paths.get(folder.getPath().toFileString()),
                        Paths.get(uri.toFileString()));
            } catch (RuntimeException e) {
                return false;
            }
        };
    }

    /** One warning on an opened file the build skips, so its silence is explained. */
    private static Issue notCompiledWarning(URI uri) {
        Issue.IssueImpl issue = new Issue.IssueImpl();
        issue.setSeverity(Severity.WARNING);
        issue.setType(CheckType.NORMAL);
        issue.setCode(NOT_COMPILED_CODE);
        issue.setUriToProblem(uri);
        issue.setLineNumber(1);
        issue.setColumn(1);
        issue.setOffset(0);
        issue.setLength(0);
        issue.setLineNumberEnd(1);
        issue.setColumnEnd(1);
        issue.setMessage("This file is not compiled: generate and simulate skip it (a project marked by src/"
                + " compiles only its src/ folder; hidden folders are skipped). Its definitions do not count.");
        return issue;
    }

    static final String NOT_COMPILED_CODE = "neosyn.notCompiled";

    private static final Set<String> BUILTIN_MODELS = Set.of("Mem.cg", "Fifo.cg", "Lib.cg", "Math.cg");

    private static boolean isBuiltinModelCopy(URI uri) {
        return uri != null && uri.isFile() && uri.segmentCount() >= 2
                && "builtin-cg".equals(uri.segment(uri.segmentCount() - 2))
                && BUILTIN_MODELS.contains(uri.lastSegment());
    }

    /** Lazily build a {@link Diagnostician} that actually runs {@link CgValidator}. */
    private Diagnostician getCgDiagnostician() {
        if (built) {
            return cgDiagnostician;
        }
        synchronized (this) {
            if (built) {
                return cgDiagnostician;
            }
            built = true;
            try {
                cgDiagnostician = CgDiagnostician.create(registrarProvider.get(),
                        validatorProvider.get(), languageName);
            } catch (Exception e) {
                ServerUtils.debugLog("[CgResourceValidator] could not build language-aware "
                        + "diagnostician: " + e.getMessage());
                cgDiagnostician = null;
            }
            return cgDiagnostician;
        }
    }
}
