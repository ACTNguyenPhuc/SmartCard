package com.smartresident.model;

import java.time.LocalDateTime;

public record CardLog(LocalDateTime time, String action, String detail) {
}
