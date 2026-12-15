import { NavLink } from 'react-router-dom';

export default function Navbar() {
  return (
    <nav className="navbar">
      <div className="navbar-brand">
        <NavLink to="/">Focus Stack</NavLink>
      </div>
      <ul className="navbar-links">
        <li>
          <NavLink to="/" end>
            Dashboard
          </NavLink>
        </li>
        <li>
          <NavLink to="/cameras">Cameras</NavLink>
        </li>
        <li>
          <NavLink to="/jobs">Jobs</NavLink>
        </li>
        <li>
          <NavLink to="/gallery">Gallery</NavLink>
        </li>
        <li><NavLink to="/series">Series</NavLink></li>
        <li><NavLink to="/portrait">Portrait</NavLink></li>
        <li><NavLink to="/imports">Originals</NavLink></li>
        <li><NavLink to="/capture-recipes">Recipes</NavLink></li>
        <li>
          <NavLink to="/hdr-timelapse">HDR Timelapse</NavLink>
        </li>
        <li>
          <NavLink to="/face-orbit">Face Orbit</NavLink>
        </li>
        <li>
          <NavLink to="/observer">Observer</NavLink>
        </li>
        <li>
          <NavLink to="/astro">Astro</NavLink>
        </li>
        <li>
          <NavLink to="/integrations/fresnel">Fresnel</NavLink>
        </li>
        <li>
          <NavLink to="/plugins">Plugins</NavLink>
        </li>
      </ul>
    </nav>
  );
}
