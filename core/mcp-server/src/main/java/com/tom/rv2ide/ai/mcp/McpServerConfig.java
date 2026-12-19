/*
 * This file is part of AndroidCodeStudio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ai.mcp;

/**
 * 对外 MCP server 的配置。
 *
 * <p>默认只绑定 {@code 127.0.0.1}：外部客户端经 {@code adb forward tcp:8765 tcp:8765}
 * 访问；要开局域网访问必须显式把 {@code bindHost} 设为 {@code 0.0.0.0}。
 *
 * <p>令牌是必填项（{@link Builder#build()} 校验非空）：本服务能驱动设备上的构建与安装，
 * 不允许无鉴权运行。
 */
public final class McpServerConfig {

  public static final String DEFAULT_BIND_HOST = "127.0.0.1";
  public static final int DEFAULT_PORT = 8765;
  public static final int DEFAULT_MAX_BODY_BYTES = 1024 * 1024;
  public static final int DEFAULT_MAX_CONCURRENT_REQUESTS = 4;
  public static final int DEFAULT_READ_TIMEOUT_MS = 15_000;
  public static final String DEFAULT_SERVER_NAME = "AndroidCodeStudio";
  public static final String DEFAULT_SERVER_VERSION = "1.0.0";

  private final String bindHost;
  private final int port;
  private final String bearerToken;
  private final int maxBodyBytes;
  private final int maxConcurrentRequests;
  private final int readTimeoutMs;
  private final String serverName;
  private final String serverVersion;

  private McpServerConfig(Builder builder) {
    this.bindHost = builder.bindHost;
    this.port = builder.port;
    this.bearerToken = builder.bearerToken;
    this.maxBodyBytes = builder.maxBodyBytes;
    this.maxConcurrentRequests = builder.maxConcurrentRequests;
    this.readTimeoutMs = builder.readTimeoutMs;
    this.serverName = builder.serverName;
    this.serverVersion = builder.serverVersion;
  }

  public String getBindHost() {
    return bindHost;
  }

  public int getPort() {
    return port;
  }

  public String getBearerToken() {
    return bearerToken;
  }

  public int getMaxBodyBytes() {
    return maxBodyBytes;
  }

  public int getMaxConcurrentRequests() {
    return maxConcurrentRequests;
  }

  public int getReadTimeoutMs() {
    return readTimeoutMs;
  }

  public String getServerName() {
    return serverName;
  }

  public String getServerVersion() {
    return serverVersion;
  }

  public static Builder builder() {
    return new Builder();
  }

  public static final class Builder {
    private String bindHost = DEFAULT_BIND_HOST;
    private int port = DEFAULT_PORT;
    private String bearerToken = "";
    private int maxBodyBytes = DEFAULT_MAX_BODY_BYTES;
    private int maxConcurrentRequests = DEFAULT_MAX_CONCURRENT_REQUESTS;
    private int readTimeoutMs = DEFAULT_READ_TIMEOUT_MS;
    private String serverName = DEFAULT_SERVER_NAME;
    private String serverVersion = DEFAULT_SERVER_VERSION;

    public Builder bindHost(String value) {
      this.bindHost = value == null || value.trim().isEmpty() ? DEFAULT_BIND_HOST : value.trim();
      return this;
    }

    /** 端口；0 表示由系统分配临时端口（仅测试用，生产从偏好读取固定端口）。 */
    public Builder port(int value) {
      this.port = value;
      return this;
    }

    public Builder bearerToken(String value) {
      this.bearerToken = value == null ? "" : value.trim();
      return this;
    }

    public Builder maxBodyBytes(int value) {
      this.maxBodyBytes = value;
      return this;
    }

    public Builder maxConcurrentRequests(int value) {
      this.maxConcurrentRequests = value;
      return this;
    }

    public Builder readTimeoutMs(int value) {
      this.readTimeoutMs = value;
      return this;
    }

    public Builder serverName(String value) {
      this.serverName = value;
      return this;
    }

    public Builder serverVersion(String value) {
      this.serverVersion = value;
      return this;
    }

    public McpServerConfig build() {
      if (port < 0 || port > 65535) {
        throw new IllegalArgumentException("端口必须在 0-65535 之间");
      }
      if (bearerToken.isEmpty()) {
        // 没有鉴权就不允许启动：服务能驱动构建、安装与设备操作。
        throw new IllegalArgumentException("MCP server 必须配置访问令牌");
      }
      if (maxBodyBytes <= 0) {
        throw new IllegalArgumentException("请求体上限必须为正数");
      }
      if (maxConcurrentRequests <= 0) {
        throw new IllegalArgumentException("并发上限必须为正数");
      }
      return new McpServerConfig(this);
    }
  }
}
