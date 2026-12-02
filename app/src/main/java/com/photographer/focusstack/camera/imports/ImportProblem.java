package com.photographer.focusstack.camera.imports;

import org.springframework.http.HttpStatus;

public final class ImportProblem extends RuntimeException {
    final HttpStatus status;
    ImportProblem(HttpStatus status, String code) {
        super(code);
        this.status = status;
    }

    public HttpStatus status() { return status; }
}
