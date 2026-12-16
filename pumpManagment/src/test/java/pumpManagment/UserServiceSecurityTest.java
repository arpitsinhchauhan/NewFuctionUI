package pumpManagment;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import pumpManagment.config.PumpPasswordEncoder;
import pumpManagment.model.DAOUser;
import pumpManagment.repository.UserRepository;
import pumpManagment.service.UserService;

import java.util.Collections;
import java.util.Optional;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.Silent.class)
public class UserServiceSecurityTest {

    @InjectMocks
    private UserService userService;

    @Mock
    private UserRepository userRepository;

    @Mock
    private PumpPasswordEncoder pumpPasswordEncoder;

    private DAOUser employee1;
    private DAOUser otherEmployee;
    private DAOUser manager1;

    @Before
    public void setUp() {
        employee1 = new DAOUser();
        employee1.setId(11L);
        employee1.setUsername("emp1");
        employee1.setPassword("ENC_OLD");
        employee1.setRole("EMPLOYEE");
        employee1.setManagerId(100L);
        employee1.setPumpId(1L);

        otherEmployee = new DAOUser();
        otherEmployee.setId(22L);
        otherEmployee.setUsername("emp2");
        otherEmployee.setPassword("ENC_OTHER");
        otherEmployee.setRole("EMPLOYEE");
        otherEmployee.setManagerId(200L);
        otherEmployee.setPumpId(2L);

        manager1 = new DAOUser();
        manager1.setId(100L);
        manager1.setUsername("mgr1");
        manager1.setRole("PUMP_MANAGER");
        manager1.setPumpId(1L);

        when(userRepository.findByUsername("emp1")).thenReturn(employee1);
        when(userRepository.findByUsername("mgr1")).thenReturn(manager1);
        when(userRepository.findById(11L)).thenReturn(Optional.of(employee1));
        when(userRepository.findById(22L)).thenReturn(Optional.of(otherEmployee));
    }

    @After
    public void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void authenticate(String username, String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        username, "pw", Collections.singletonList(new SimpleGrantedAuthority(role))
                )
        );
    }

    @Test
    public void changePasswordByUserId_IgnoresSpoofedLoggedInUserIdForEmployee() throws Exception {
        authenticate("emp1", "EMPLOYEE");
        when(pumpPasswordEncoder.matches("wrongOld", "ENC_OTHER")).thenReturn(false);

        try {
            // Spoofing loggedInUserId=100L (manager) must NOT bypass oldPassword verification
            userService.changePasswordByUserId(22L, "wrongOld", "newPass", 100L);
            fail("Expected Exception when employee tries to reset another user with wrong old password");
        } catch (Exception ex) {
            verify(userRepository, never()).save(any(DAOUser.class));
        }
    }

    @Test
    public void changePasswordByUserId_ManagerCanResetOwnEmployeeWithoutOldPassword() throws Exception {
        authenticate("mgr1", "PUMP_MANAGER");
        when(pumpPasswordEncoder.encode("newPass")).thenReturn("ENC_NEW");

        userService.changePasswordByUserId(11L, null, "newPass", null);

        assertEquals("ENC_NEW", employee1.getPassword());
        verify(userRepository, times(1)).save(employee1);
    }

    @Test
    public void changePasswordByUserId_ManagerCannotResetOtherManagersEmployee() throws Exception {
        authenticate("mgr1", "PUMP_MANAGER");

        try {
            userService.changePasswordByUserId(22L, null, "newPass", 100L);
            fail("Expected Exception when manager tries to reset another pump's employee without old password");
        } catch (Exception ex) {
            verify(userRepository, never()).save(otherEmployee);
        }
    }
}
