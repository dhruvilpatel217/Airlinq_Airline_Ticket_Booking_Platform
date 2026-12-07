package com.airlinq.userservice.entity;

import com.airlinq.userservice.enums.Role;
import com.airlinq.userservice.enums.UserStatus;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@AllArgsConstructor
@NoArgsConstructor
@Getter
@Setter
@Builder
@Table(
        name = "user"
)
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(
            name="name",
            nullable = false,
            length = 100
    )
    private String name;

    @Column(
            name="email",
            nullable = false,
            length = 100,
            unique = true
    )
    private String email;

    @Column(
            name="username",
            nullable = false,
            length = 100,
            unique = true
    )
    private String username;

    @Column(
            name="password",
            nullable = false,
            length = 255
    )
    private String password;

    @Column(
            name = "phone",
            length = 20
    )
    private String phone;

    @Enumerated(EnumType.STRING)
    @Column(
            name = "role",
            nullable = false,
            length = 30
    )
    private Role role;

    @Enumerated(EnumType.STRING)
    @Column(
            name = "status",
            nullable = false,
            length = 20
    )
    private UserStatus status;

    @Column(
            name = "created_at",
            nullable = false
    )
    private LocalDateTime createdAt;

    @Column(
            name = "updated_at"
    )
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        LocalDateTime now = LocalDateTime.now();

        createdAt = now;
        updatedAt = now;

        if (status == null) {
            status = UserStatus.ACTIVE;
        }
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
