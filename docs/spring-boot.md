# Spring Boot 项目如何接入

本说明提供 Maven 配置参考；仓库自动运行的 demo 是普通 JAR，**没有在真实 Spring Boot 应用上验证以下配置**。接入时应在自己的模块和框架版本上执行回归。不要把最终可执行 boot JAR 直接交给 JarGuard。

## 模块与打包顺序

```text
license-issuer（独立服务或内部工具，持有私钥，不作为客户端依赖）

business-core（普通 JAR：验签器 + 核心算法）
    -> jar:jar
    -> JarGuard
    -> business-core-protected.jar
    -> 重新签名（如果有代码签名要求）
    -> Maven 发布 protected classifier

web-app（Spring Boot，只依赖 business-core 的 protected classifier）
    -> spring-boot:repackage
    -> BOOT-INF/lib/business-core-...-protected.jar
```

保持 HTTP Controller、Spring 配置、DTO 和实体类的稳定名称通常更容易接入。优先保护不依赖框架反射的纯算法和验签逻辑；需要注入的门面可以保留在边界。启用参数名移除前，检查 `@PathVariable`、`@RequestParam`、构造器注入等是否依赖参数名。

## 先在内部仓库安装工具

在本项目根目录：

```text
mvn clean install
```

这会把 `dev.jarguard:jar-guard:0.1.0` 安装到本机 Maven 仓库。团队 CI 应将工具发布到内部制品仓库，使用受控版本；不要依赖某台开发机的绝对路径。

## 业务模块配置参考

以下内容合并到业务模块 `business-core/pom.xml` 的 `<build>` 中；`finalName` 与配置文件里的文件名需要一致。

```xml
<build>
  <finalName>business-core</finalName>
  <plugins>
    <!-- 默认 jar:jar 先生成普通 JAR，然后执行本插件。 -->
    <plugin>
      <groupId>org.codehaus.mojo</groupId>
      <artifactId>exec-maven-plugin</artifactId>
      <version>3.6.2</version>
      <dependencies>
        <dependency>
          <groupId>dev.jarguard</groupId>
          <artifactId>jar-guard</artifactId>
          <version>0.1.0</version>
        </dependency>
      </dependencies>
      <executions>
        <execution>
          <id>protect-business-core</id>
          <phase>package</phase>
          <goals><goal>java</goal></goals>
          <configuration>
            <mainClass>dev.jarguard.JarGuard</mainClass>
            <includeProjectDependencies>false</includeProjectDependencies>
            <includePluginDependencies>true</includePluginDependencies>
            <arguments>
              <argument>--config</argument>
              <argument>${project.basedir}/guard.properties</argument>
            </arguments>
          </configuration>
        </execution>
      </executions>
    </plugin>
    <plugin>
      <groupId>org.codehaus.mojo</groupId>
      <artifactId>build-helper-maven-plugin</artifactId>
      <version>3.6.0</version>
      <executions>
        <execution>
          <id>attach-protected-jar</id>
          <phase>verify</phase>
          <goals><goal>attach-artifact</goal></goals>
          <configuration>
            <artifacts>
              <artifact>
                <file>${project.build.directory}/business-core-protected.jar</file>
                <type>jar</type>
                <classifier>protected</classifier>
              </artifact>
            </artifacts>
          </configuration>
        </execution>
      </executions>
    </plugin>
  </plugins>
</build>
```

将以下配置保存为 `business-core/guard.properties`。路径相对该文件解析；JarGuard 不会替换 `${project.*}` Maven 表达式，所以这里使用与 `finalName` 对应的具体文件名。

```properties
input=target/business-core.jar
output=target/business-core-protected.jar
mapping=target/business-core.mapping.txt
include=com.acme.license.**,com.acme.algorithm.**
exclude=com.acme.license.dto.**,com.acme.license.config.**
encryptStrings=false
stripDebug=true
renamePrivate=false
keepMembers=com.acme.license.ReflectionModel#*
stripSignatures=false
overwrite=false
```

初次接入保留 `renamePrivate=false`。检查完反射和框架规则后，再对审计过的类开启重命名。每次使用 `mvn clean install`，避免上次 `target` 产物触发已有输出拒绝；不要把 `overwrite=true` 当成忽略构建产物来源的办法。

业务模块必须输出普通 JAR，不应执行 `spring-boot:repackage`。若输入 JAR 已签名，先调整流水线顺序，尽量将签名安排在混淆后。确需移除输入签名时，显式设置 `stripSignatures=true`，随后重新签名输出，不能沿用原签名。

## Web 模块依赖 protected 产物

```xml
<dependency>
  <groupId>com.acme</groupId>
  <artifactId>business-core</artifactId>
  <version>1.0.0</version>
  <classifier>protected</classifier>
</dependency>
```

`business-core` 原始产物和 protected 产物包含相同类名，不能同时进入 Web 应用。检查是否有其他依赖传递引入了无 classifier 的原始业务模块；需要时配置 Maven exclusions。

先执行业务模块 `mvn clean install`，再构建 Web 模块；多模块 reactor 构建也必须走到 `verify`/`install`，使 protected artifact 完成 attach。只执行 `package` 不会触发上面的 verify 阶段 attach。

Web 模块再执行原有的 `spring-boot:repackage`。通过 `jar tf target/你的应用.jar` 检查 `BOOT-INF/lib`，确认只有预期的业务产物；同时执行完整的应用启动和授权业务测试。普通 JAR demo 的成功不代表 Spring Boot 依赖注入、JSON 映射或生产性能已验证。

发布物应只包含公钥、授权客户端和必要依赖。将私钥、签发器、原始业务 JAR、映射及构建日志保存到受控位置，避免它们进入客户安装包。
